package app.m0

import android.app.Application
import app.m0.answering.AnswerForegroundService
import app.m0.answering.AnswerKeepAlive
import app.m0.answering.BackgroundAnswerHint
import app.m0.core.data.backup.BackupManager
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.entitlement.PersonalBuildEntitlement
import app.m0.core.data.entitlement.VerifiedPlayEntitlementStore
import app.m0.core.data.identity.IdentityManager
import app.m0.core.data.memory.MemoryPreferences
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.core.data.repository.SqliteFolderRepository
import app.m0.core.data.repository.SqliteMemoryRepository
import app.m0.core.data.repository.SqliteDocumentPreviewRepository
import app.m0.core.data.repository.SqliteSearchRepository
import app.m0.data.LocalChatRepository
import app.m0.core.domain.repository.ChatRepository
import app.m0.core.domain.repository.DocumentPreviewRepository
import app.m0.core.domain.repository.FolderRepository
import app.m0.core.domain.repository.MemoryRepository
import app.m0.core.domain.repository.SearchRepository
import app.m0.indexing.EmbeddingIndexScheduler
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.ingest.worker.IngestionScheduler
import app.m0.intelligence.engine.RetrievalPipeline
import app.m0.models.LocalModelManager
import app.m0.runtime.AdaptiveRuntime
import app.m0.runtime.RuntimeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class M0Application : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var dbHelper: M0DatabaseHelper
        private set
    lateinit var memoryRepository: MemoryRepository
        private set
    lateinit var chatRepository: ChatRepository
        private set
    lateinit var searchRepository: SearchRepository
        private set
    lateinit var folderRepository: FolderRepository
        private set
    lateinit var documentPreviewRepository: DocumentPreviewRepository
        private set
    lateinit var ingestionScheduler: IngestionScheduler
        private set
    lateinit var embeddingIndexScheduler: EmbeddingIndexScheduler
        private set
    lateinit var retrievalPipeline: RetrievalPipeline
        private set
    lateinit var localModelManager: LocalModelManager
        private set
    lateinit var verifiedEntitlementStore: VerifiedPlayEntitlementStore
        private set
    lateinit var backupManager: BackupManager
        private set
    lateinit var identityManager: IdentityManager
        private set
    lateinit var adaptiveRuntime: AdaptiveRuntime
        private set
    lateinit var memoryPreferences: MemoryPreferences
        private set

    /** Keeps an answer running in a foreground service while the reader is away from M0. */
    val answerKeepAlive = AnswerKeepAlive { AnswerForegroundService.start(this) }

    /** Lazy: it reads preferences, which need the base context attached in onCreate. */
    val backgroundAnswerHint by lazy { BackgroundAnswerHint(this) }

    override fun onCreate() {
        super.onCreate()
        dbHelper = M0DatabaseHelper.getInstance(this)
        backupManager = BackupManager(this, dbHelper)
        verifiedEntitlementStore = VerifiedPlayEntitlementStore(this)
        identityManager = IdentityManager(this)
        memoryPreferences = MemoryPreferences(this)
        memoryRepository = SqliteMemoryRepository(dbHelper).apply {
            val engine = TwoPassIngestionEngine(dbHelper)
            entityIndexer = { database, documentId, chunkId, text, now ->
                engine.indexTextEntities(database, documentId, chunkId, text, now)
            }
        }
        ingestionScheduler = IngestionScheduler(this)
        embeddingIndexScheduler = EmbeddingIndexScheduler(this)
        val schedulePurge = { ingestionScheduler.enqueueDeletionPurge() }
        (memoryRepository as SqliteMemoryRepository).onContentSoftDeleted = schedulePurge
        adaptiveRuntime = AdaptiveRuntime(this)
        localModelManager = LocalModelManager(
            this,
            memoryBudgetBytes = { adaptiveRuntime.liveUsableBytes() }
        ) { adaptiveRuntime.config.value }
        adaptiveRuntime.residentModelBytes = { localModelManager.residentModelBytes() }
        retrievalPipeline = RetrievalPipeline(
            dbHelper = dbHelper,
            activeEmbedder = { localModelManager.activeEmbedder() },
            activeReranker = { localModelManager.activeReranker() }
        )
        val sqliteSearch = SqliteSearchRepository(dbHelper).apply { onContentSoftDeleted = schedulePurge }
        chatRepository = LocalChatRepository(
            dbHelper = dbHelper,
            memoryRepository = memoryRepository,
            retrievalPipeline = retrievalPipeline,
            identityManager = identityManager,
            activeGenerator = { localModelManager.activeGenerator().takeIf { adaptiveRuntime.modelFits } },
            runtimeConfig = { adaptiveRuntime.config.value },
            learnFromChats = { memoryPreferences.learnFromChats.value },
            onGenerationStarted = { adaptiveRuntime.beginGeneration() },
            onGenerationFinished = { adaptiveRuntime.endGeneration() },
            onAnswerStarted = { answerKeepAlive.begin() },
            onAnswerFinished = { answerKeepAlive.end() },
            runtimeNotice = adaptiveRuntime.mode
                .map { (it as? RuntimeMode.RetrievalOnly)?.userMessage }
                .stateIn(
                    applicationScope,
                    SharingStarted.Eagerly,
                    (adaptiveRuntime.mode.value as? RuntimeMode.RetrievalOnly)?.userMessage
                )
        )
        searchRepository = sqliteSearch
        documentPreviewRepository = SqliteDocumentPreviewRepository(dbHelper)
        folderRepository = SqliteFolderRepository(dbHelper, this) { expedited ->
            // enqueueScan reads WorkManager's queue for a user's scan (a short blocking query).
            withContext(Dispatchers.IO) { ingestionScheduler.enqueueScan(expedited) }
        }
        adaptiveRuntime.startWatchingThermals()
        // Sweeps deletions soft-deleted before the purge existed, or whose purge was interrupted.
        schedulePurge()
        applicationScope.launch(Dispatchers.IO) {
            runCatching { ingestionScheduler.refreshQueuedScan() }
            // Keeps a selected folder in step with its files: one periodic scan while the app is
            // closed, and one quiet scan per app open (skipped when no folder is selected or a
            // scan is already queued or running).
            runCatching { ingestionScheduler.schedulePeriodicScan() }
            runCatching { ingestionScheduler.enqueueSyncScan() }
            localModelManager.provisionSideloadedModels()
            // Overhead is measured before any model loads, so the budget subtracts what the app
            // itself costs rather than a guess, and the shape is chosen from the real model size.
            adaptiveRuntime.measureOverhead()
            adaptiveRuntime.recompute(localModelManager.activeGeneratorFile())
            if (adaptiveRuntime.modelFits) {
                localModelManager.warmUpGenerator(identityManager.staticSystemPrefix())
                // The first load reveals the model's real layer and vocabulary counts. Re-selecting
                // with them replaces an over-cautious guess, and costs one extra load at startup.
                if (adaptiveRuntime.applyModelGeometry(localModelManager.generatorGeometry())) {
                    adaptiveRuntime.recompute(localModelManager.activeGeneratorFile())
                    localModelManager.warmUpGenerator(identityManager.staticSystemPrefix())
                }
            } else {
                android.util.Log.w(
                    "M0Application",
                    "No model configuration fits this device; staying on local retrieval only."
                )
            }
        }
        // Embedding runs in a WorkManager worker (EmbeddingIndexWorker), never in this scope, so it
        // survives the app going to the background and two runs never overlap. These two triggers
        // only queue it; the scheduler ignores a call while a request is already waiting.
        applicationScope.launch(Dispatchers.IO) {
            localModelManager.state
                .map { it.embedderModelId }
                .distinctUntilChanged()
                .collect { modelId ->
                    // A newly selected model has no vectors yet, and an app start re-checks.
                    if (modelId != null) runCatching { embeddingIndexScheduler.enqueue() }
                }
        }
        applicationScope.launch(Dispatchers.IO) {
            ImportStatusNotifier.changes.collect {
                val hasUnindexed = runCatching {
                    dbHelper.readableDatabase.rawQuery(
                        "SELECT 1 FROM documents WHERE pass_a_done_at IS NOT NULL AND pass_b_done_at IS NULL AND deleted_at IS NULL LIMIT 1",
                        null
                    ).use { it.moveToFirst() }
                }.getOrDefault(false)
                if (hasUnindexed && localModelManager.activeEmbedder() != null) {
                    runCatching { embeddingIndexScheduler.enqueue() }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::adaptiveRuntime.isInitialized) adaptiveRuntime.onTrimMemory(level)
        // M0 left the screen: free the models after HIDDEN_RELEASE_MS unless it comes back first, so a
        // quick switch stays fast and the 5-minute in-app idle window never holds memory in the
        // background. An answer still running finishes first (the release waits for its lock).
        if (level == TRIM_MEMORY_UI_HIDDEN && ::localModelManager.isInitialized) {
            hiddenRelease?.cancel()
            hiddenRelease = applicationScope.launch(Dispatchers.IO) {
                delay(HIDDEN_RELEASE_MS)
                localModelManager.releaseAllRuntimes()
            }
        }
        // Free the models at once when Android is short of memory or M0 is deep in the background.
        val releaseModels = level == TRIM_MEMORY_RUNNING_LOW ||
            level == TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= TRIM_MEMORY_BACKGROUND
        if (releaseModels && ::localModelManager.isInitialized) {
            applicationScope.launch(Dispatchers.IO) { localModelManager.releaseAllRuntimes() }
        }
    }

    /** M0 is on screen again: keep the models the pending hidden release would have freed. */
    fun onUiVisible() {
        hiddenRelease?.cancel()
        hiddenRelease = null
    }

    @Volatile private var hiddenRelease: Job? = null

    fun hasCompletedOnboarding(): Boolean =
        getSharedPreferences(ONBOARDING_PREFS, MODE_PRIVATE).getBoolean(ONBOARDING_COMPLETE, false)

    fun completeOnboarding() {
        getSharedPreferences(ONBOARDING_PREFS, MODE_PRIVATE)
            .edit()
            .putBoolean(ONBOARDING_COMPLETE, true)
            .apply()
    }

    /** Returns false when Android could not durably restore the first-run state. */
    fun clearOnboardingState(): Boolean = getSharedPreferences(ONBOARDING_PREFS, MODE_PRIVATE)
        .edit()
        .clear()
        .commit()

    private companion object {
        const val ONBOARDING_PREFS = "m0_onboarding"
        /** How long the models stay loaded after M0 leaves the screen (was the 60 s idle timer). */
        const val HIDDEN_RELEASE_MS = 60_000L
        const val ONBOARDING_COMPLETE = "complete"
    }
}
