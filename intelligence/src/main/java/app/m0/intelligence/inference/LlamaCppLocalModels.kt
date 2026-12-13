package app.m0.intelligence.inference

import android.content.Context
import android.os.SystemClock
import app.m0.intelligence.device.KvGeometry
import app.m0.intelligence.device.MemoryCost
import app.m0.intelligence.device.MemoryCostCalculator
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.lifecycle.ModelLifecycle
import app.m0.llama.runtime.LlamaCppEngine
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A GGUF answer model backed by the app's own llama.cpp JNI boundary. The caller supplies an
 * app-private file selected by Model Manager; this class never opens a document-provider URI or
 * fetches a model from the network.
 */
class LlamaCppLocalGenerator(
    context: Context,
    private val modelFile: File,
    override val modelId: String,
    /**
     * Read fresh on every load, so a downgrade decided by the adaptation loop takes effect the next
     * time the model is brought up rather than at the next app start.
     */
    private val runtimeConfig: () -> RuntimeConfig,
    /**
     * Runs before this model is loaded, outside any lock. The owner frees the embedder here when
     * the two do not fit in memory together (DECISIONS 4.6).
     */
    private val beforeLoad: suspend () -> Unit = {},
    idleUnloadMs: Long = DEFAULT_IDLE_UNLOAD_MS
) : Generator, Closeable {

    private val engine = LlamaCppEngine(context.applicationContext)
    private val debugOverrides = DebugRuntimeOverrides(context.applicationContext)
    private val mutex = Mutex()
    // Saved KV state of the prewarmed prefix. The idle unload frees the cache with the model; without
    // this the first question after every unload read the ~220-token prefix again (2.9-4.1 s on the
    // phone against 181 ms reused, docs/03-intelligence/SPEED_PLAN.md). Cache dir: Android may clear it.
    private val prefixStateDir = File(context.applicationContext.cacheDir, "prefix_state")
    // The prefix the last prewarm read; the state file is keyed by it.
    @Volatile private var warmPrefix: String? = null
    @Volatile private var loaded = false
    private var loadedShape: List<Int>? = null
    // [layers, kvHeads, headDim, vocabSize]. A property of the GGUF, so it is kept across unloads.
    @Volatile private var geometry: IntArray? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifecycle = ModelLifecycle(
        scope = scope,
        idleMs = idleUnloadMs,
        onError = { android.util.Log.w("LlamaCppLocalGenerator", "Idle unload failed: ${it.message}") }
    ) { releaseWhenIdle() }

    override fun generateAnswerStream(
        question: String,
        groundingFacts: List<String>,
        extractedEntitiesSummary: String?,
        systemPromptOverride: String?,
        history: List<ConversationTurn>
    ): Flow<String> = flow {
        require(question.isNotBlank()) { "A question is required." }

        val config = runtimeConfig()
        val systemPrompt = systemPromptOverride?.takeIf(String::isNotBlank)
            ?: groundedSystemPrompt(groundingFacts, extractedEntitiesSummary, config)
        val tokenLimit =
            if (groundingFacts.isNotEmpty()) config.groundedTokenLimit else config.openTokenLimit
        val priorTurns = history
            .takeLast(config.historyTurns)
            .flatMap { listOf(it.role, it.text.trim().take(config.historyCharactersPerTurn)) }
            .toTypedArray()

        // Marked before the lock so an idle release that is already queued is cancelled, not run
        // right after this answer; marked again in the finally so idle time counts from its end.
        lifecycle.markUsed()
        // Stage times for one answer, logged without any prompt text (the question may be personal).
        val started = SystemClock.elapsedRealtime()
        val wasLoaded = loaded
        if (!loaded) beforeLoad()
        val freed = SystemClock.elapsedRealtime()
        mutex.withLock {
            val locked = SystemClock.elapsedRealtime()
            ensureLoaded(config)
            val ready = SystemClock.elapsedRealtime()
            var decoded = 0
            var prefilled = ready
            try {
                check(engine.beginGeneration(systemPrompt, question.trim(), priorTurns)) {
                    "MyMemo could not start a local answer."
                }
                prefilled = SystemClock.elapsedRealtime()
                val hardCeiling = tokenLimit + config.sentenceGraceTokens
                // The tail is kept only to decide where a sentence ends. An answer that stops
                // mid-word reads as a broken app, so once the limit is reached the model is allowed
                // a short grace period to finish the sentence it is already writing.
                val tail = StringBuilder()
                while (decoded < hardCeiling) {
                    if (decoded >= tokenLimit && endsSentence(tail)) break
                    // A cancelled collector — the reader pressed Stop, or left the screen — must
                    // end decoding at the next token instead of finishing the whole answer.
                    currentCoroutineContext().ensureActive()
                    val piece = engine.nextToken() ?: break
                    decoded++
                    if (piece.isNotEmpty()) {
                        tail.append(piece)
                        if (tail.length > TAIL_WINDOW) tail.delete(0, tail.length - TAIL_WINDOW)
                        emit(piece)
                    }
                }
            } finally {
                engine.stopGeneration()
                lifecycle.markUsed()
                val done = SystemClock.elapsedRealtime()
                android.util.Log.i(
                    "LlamaCppLocalGenerator",
                    "timing: wasLoaded=$wasLoaded freeOther=${freed - started}ms waitLock=${locked - freed}ms " +
                        "load=${ready - locked}ms prefill=${prefilled - ready}ms decode=${done - prefilled}ms " +
                        "tokens=$decoded systemChars=${systemPrompt.length} shape[ctx,ubatch,threads,batchThreads]=$loadedShape " +
                        "policyThreads=${config.threads} ${PrefillStats.describe(engine.lastPrefill())}"
                )
            }
        }
    }.flowOn(Dispatchers.Default)

    /** True when the text so far ends on a sentence terminator, ignoring trailing whitespace. */
    private fun endsSentence(tail: CharSequence): Boolean {
        for (index in tail.length - 1 downTo 0) {
            val character = tail[index]
            if (character.isWhitespace()) continue
            return character in SENTENCE_TERMINATORS
        }
        return false
    }

    suspend fun preload() {
        lifecycle.markUsed()
        if (!loaded) beforeLoad()
        withContext(Dispatchers.Default) {
            mutex.withLock {
                ensureLoaded(runtimeConfig())
            }
        }
    }

    /**
     * Loads the model if needed and reads [systemPrefix] into its empty KV cache, so the first
     * question only has to read what comes after it. [systemPrefix] is the leading text that every
     * grounded system prompt starts with (`SystemPromptBuilder.staticPrefix`). Costs the prefill of
     * that prefix once; a cache that already holds a conversation is left alone. Call it after the
     * model has loaded and no question is waiting. Returns the number of tokens read, 0 if none.
     * Only the sizes are logged, never the text.
     */
    suspend fun prewarm(systemPrefix: String): Int {
        if (systemPrefix.isBlank()) return 0
        // Set before the load, so the load can restore this prefix from disk instead of reading it.
        warmPrefix = systemPrefix
        lifecycle.markUsed()
        if (!loaded) beforeLoad()
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                val started = SystemClock.elapsedRealtime()
                ensureLoaded(runtimeConfig())
                val ready = SystemClock.elapsedRealtime()
                // The model may have been loaded before the prefix was known (the geometry read at
                // startup does that), so the load could not restore it: try the saved state first,
                // and read the prefix only when there is none (prewarm does nothing on a filled cache).
                restorePrefixState()
                val tokens = engine.prewarm(systemPrefix)
                if (tokens > 0) savePrefixState()
                lifecycle.markUsed()
                android.util.Log.i(
                    "LlamaCppLocalGenerator",
                    "prewarm: tokens=$tokens load=${ready - started}ms " +
                        "read=${SystemClock.elapsedRealtime() - ready}ms prefixChars=${systemPrefix.length}"
                )
                tokens
            }
        }
    }

    /**
     * [layers, kvHeads, headDim, vocabSize] of the loaded model, so the device budget can stop using
     * conservative defaults. Loads the model if it is not already up.
     */
    suspend fun modelGeometry(): IntArray? {
        lifecycle.markUsed()
        if (!loaded) beforeLoad()
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                ensureLoaded(runtimeConfig())
                engine.modelGeometry()
            }
        }
    }

    /**
     * What this model costs in memory at the current [RuntimeConfig], or null until it has been
     * loaded once and its real geometry is known. The residency decision (both models in memory, or
     * one at a time) is only made from numbers read out of the GGUF, never from the conservative
     * defaults.
     */
    fun memoryCost(appOverheadBytes: Long): MemoryCost? {
        val values = geometry ?: return null
        val config = runtimeConfig()
        return MemoryCost(
            weightsBytes = modelFile.length(),
            computeBufferBytes = MemoryCostCalculator.computeBufferBytes(config.microBatchTokens, values[3]),
            kvCacheBytes = MemoryCostCalculator.kvCacheBytes(
                config.contextTokens,
                KvGeometry(layers = values[0], kvHeads = values[1], headDim = values[2])
            ),
            appOverheadBytes = appOverheadBytes
        )
    }

    /** What this model holds in memory now: its cost without the app's overhead while loaded, else 0. */
    fun residentBytes(): Long =
        if (!loaded) 0L else memoryCost(appOverheadBytes = 0L)?.totalBytes ?: modelFile.length()

    /**
     * Frees the weights, the context and the KV cache without discarding this instance. Waits for an
     * answer in progress to finish. The next answer reloads the model and prefills from scratch.
     */
    suspend fun releaseRuntime() = withContext(Dispatchers.Default) {
        mutex.withLock { unloadLocked() }
    }

    /**
     * The idle timer's release. Idleness is checked again inside the lock: an answer that began
     * while this call was waiting for it must not be followed by an unload.
     */
    private suspend fun releaseWhenIdle(): Unit = withContext(Dispatchers.Default) {
        mutex.withLock { if (lifecycle.isIdle()) unloadLocked() }
    }

    private fun unloadLocked() {
        if (loaded) {
            engine.unload()
            loaded = false
            loadedShape = null
        }
    }

    override fun close() {
        scope.cancel()
        engine.close()
    }

    private fun ensureLoaded(policy: RuntimeConfig) {
        val config = debugOverrides.applyTo(policy)
        val shape = listOf(config.contextTokens, config.microBatchTokens, config.threads, config.batchThreads)
        // A shape change is a real reload: context size and micro-batch decide allocations that
        // llama.cpp makes once, when the context is created.
        if (loaded && loadedShape == shape) return
        check(
            engine.load(
                modelFile,
                contextSize = config.contextTokens,
                microBatchTokens = config.microBatchTokens,
                threads = config.threads,
                batchThreads = config.batchThreads,
                embeddingMode = false,
                temperature = TEMPERATURE
            )
        ) {
            "MyMemo could not load the selected local GGUF answer model."
        }
        loaded = true
        loadedShape = shape
        geometry = engine.modelGeometry() ?: geometry
        restorePrefixState()
    }

    private fun prefixStateFile(): File? {
        val prefix = warmPrefix ?: return null
        val shape = loadedShape ?: return null
        return File(
            prefixStateDir,
            PrefixStateKey.of(modelFile.absolutePath, modelFile.length(), modelFile.lastModified(), shape, prefix)
        )
    }

    /** After a fresh prewarm: keep only this state on disk. Best effort; a failure costs one prefill later. */
    private fun savePrefixState() {
        val file = prefixStateFile() ?: return
        runCatching {
            prefixStateDir.mkdirs()
            prefixStateDir.listFiles()?.filter { it != file }?.forEach { it.delete() }
            val started = SystemClock.elapsedRealtime()
            val tokens = engine.savePrefixState(file)
            android.util.Log.i(
                "LlamaCppLocalGenerator",
                "prefixState: saved tokens=$tokens ms=${SystemClock.elapsedRealtime() - started} bytes=${file.length()}"
            )
        }.onFailure { android.util.Log.w("LlamaCppLocalGenerator", "prefixState: save failed: ${it.javaClass.simpleName}") }
    }

    /** After a load: bring the prefix back from disk when this model, shape and prefix saved one. */
    private fun restorePrefixState() {
        val file = prefixStateFile()?.takeIf { it.isFile } ?: return
        runCatching {
            val started = SystemClock.elapsedRealtime()
            val tokens = engine.loadPrefixState(file)
            android.util.Log.i(
                "LlamaCppLocalGenerator",
                "prefixState: restored tokens=$tokens ms=${SystemClock.elapsedRealtime() - started}"
            )
            // 0 also means "the cache already holds a conversation", so the file is kept: a bad file
            // only costs a failed read of a few milliseconds, and the next prewarm overwrites it.
        }.onFailure { android.util.Log.w("LlamaCppLocalGenerator", "prefixState: restore failed: ${it.javaClass.simpleName}") }
    }

    private fun groundedSystemPrompt(
        facts: List<String>,
        entitySummary: String?,
        config: RuntimeConfig
    ): String = buildString {
        appendLine("You are MyMemo, a smart, conversational, and completely private on-device AI assistant.")
        appendLine("Always reply in English, even when the user writes in Hinglish or Hindi.")
        if (facts.isEmpty()) {
            appendLine("Converse naturally, fluently, and helpfully with the user.")
        } else {
            appendLine("Answer accurately using only the SOURCE FACTS below.")
            appendLine("If the facts do not answer the question, say that the local documents do not provide the answer.")
            appendLine("Do not invent names, dates, numbers, passwords, or citations.")
            entitySummary?.trim()?.takeIf(String::isNotEmpty)?.let {
                appendLine("EXTRACTED ENTITIES: ${it.take(MAX_ENTITY_SUMMARY_CHARACTERS)}")
            }
            appendLine("SOURCE FACTS:")
            facts.asSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .take(config.maxGroundingFacts)
                .forEachIndexed { index, fact ->
                    appendLine("[${index + 1}] ${fact.take(config.maxFactCharacters)}")
                }
        }
    }

    private companion object {
        /**
         * How long an unused answer model stays in memory while M0 is open. Was 60 s
         * (ARCHITECTURE.md section 4); measured 2026-11-22 on the phone, a question after 75 s idle
         * paid a 2.6 s reload plus the embedder's. A person reads an answer and asks the next one
         * within minutes, so 5 min. Leaving M0 still frees both models after
         * `M0Application.HIDDEN_RELEASE_MS`, and memory pressure frees them at once (onTrimMemory).
         */
        const val DEFAULT_IDLE_UNLOAD_MS = 5 * 60_000L

        /**
         * Sampling temperature. ponytail: this is the last tuned number outside [RuntimeConfig];
         * it moves there when that type gains the field.
         */
        const val TEMPERATURE = 0.4f
        const val MAX_ENTITY_SUMMARY_CHARACTERS = 600
        const val TAIL_WINDOW = 24
        val SENTENCE_TERMINATORS = charArrayOf(
            '.', '!', '?', '।', ':', '…', ')', '"', '\''
        )
    }
}

/**
 * A separately selected embedding GGUF. Vectors are normalized by the native layer and encoded
 * as little-endian float32 bytes, which is the stable representation persisted in `vector_meta`.
 */
class LlamaCppLocalEmbedder(
    context: Context,
    private val modelFile: File,
    override val modelId: String,
    private val declaredDimension: Int,
    /** Read fresh on every load, like the generator's: context length and threads come from it. */
    private val runtimeConfig: () -> RuntimeConfig,
    /**
     * Runs before this model is loaded, outside any lock. The owner frees the answer model here
     * when the two do not fit in memory together (DECISIONS 4.6).
     */
    private val beforeLoad: suspend () -> Unit = {},
    /**
     * Asked once a query has been embedded: true when the budget holds the embedder and the answer
     * model together, so the embedder may stay loaded until the idle timer frees it.
     */
    private val keepResident: () -> Boolean = { false },
    idleUnloadMs: Long = DEFAULT_IDLE_UNLOAD_MS,
    /** True for EmbeddingGemma: queries and passages get the model card's task prompts. */
    private val usesGemmaPrompts: Boolean = false
) : Embedder, Closeable {

    override val indexKey: String =
        if (usesGemmaPrompts) "$modelId+${EmbeddingGemmaPrompts.FORMAT_VERSION}" else modelId

    override suspend fun embedQuery(query: String): ByteArray =
        embed(if (usesGemmaPrompts) EmbeddingGemmaPrompts.query(query) else query)

    override suspend fun embedDocument(title: String?, text: String): ByteArray =
        embed(if (usesGemmaPrompts) EmbeddingGemmaPrompts.document(title, text) else text)

    private val engine = LlamaCppEngine(context.applicationContext)
    private val mutex = Mutex()
    @Volatile private var loaded = false
    private var actualDimension: Int = declaredDimension
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifecycle = ModelLifecycle(
        scope = scope,
        idleMs = idleUnloadMs,
        onError = { android.util.Log.w("LlamaCppLocalEmbedder", "Idle unload failed: ${it.message}") }
    ) { releaseWhenIdle() }

    override val dimension: Int
        get() = actualDimension

    init {
        require(declaredDimension > 0) { "An embedding model must declare a positive vector dimension." }
    }

    override suspend fun embed(text: String): ByteArray {
        lifecycle.markUsed()
        if (!loaded) beforeLoad()
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                ensureLoaded()
                val vector = engine.embed(text)
                lifecycle.markUsed()
                if (actualDimension != vector.size) {
                    android.util.Log.i(
                        "LlamaCppLocalEmbedder",
                        "Adapting embedding dimension from $actualDimension to actual output ${vector.size}"
                    )
                    actualDimension = vector.size
                }
                ByteBuffer.allocate(vector.size * Float.SIZE_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .also { buffer -> buffer.asFloatBuffer().put(vector) }
                    .array()
            }
        }
    }

    /**
     * Frees the embedder once a single query has been embedded, unless the memory budget holds it
     * beside the answer model. Indexing embeds thousands of chunks in a row and never calls this.
     */
    override suspend fun onQueryEmbedded() {
        if (!keepResident()) releaseRuntime()
    }

    /**
     * What this model costs in memory: its weights, which are memory-mapped, plus the graph
     * overhead. An embedding model produces no logits, so the vocabulary-sized term is zero, and
     * the non-causal models used here keep no KV cache.
     */
    fun memoryBytes(): Long =
        modelFile.length() + MemoryCostCalculator.computeBufferBytes(INPUT_TOKENS, vocabSize = 0)

    /** What this model holds in memory now: [memoryBytes] while loaded, else 0. */
    fun residentBytes(): Long = if (loaded) memoryBytes() else 0L

    /**
     * Frees the embedding model's weights and context while keeping this instance usable. The
     * embedder and the answer model do not fit in a small device's memory at the same time, and an
     * embedding model is only needed while indexing — holding it afterwards costs the answer model
     * the page cache it needs for every token.
     */
    suspend fun releaseRuntime() = withContext(Dispatchers.Default) {
        mutex.withLock { unloadLocked() }
    }

    /** The idle timer's release; idleness is re-checked inside the lock, as for the generator. */
    private suspend fun releaseWhenIdle(): Unit = withContext(Dispatchers.Default) {
        mutex.withLock { if (lifecycle.isIdle()) unloadLocked() }
    }

    private fun unloadLocked() {
        if (loaded) {
            engine.unload()
            loaded = false
        }
    }

    override fun close() {
        scope.cancel()
        engine.close()
    }

    private fun ensureLoaded() {
        if (loaded) return
        val config = runtimeConfig()
        check(
            engine.load(
                modelFile,
                // Only INPUT_TOKENS are ever read in one pass, so a bigger context (the answer model's
                // 3-4k) would only reserve memory the embedder never touches.
                contextSize = minOf(config.contextTokens, INPUT_TOKENS),
                // A non-causal embedding model needs its whole input in one micro-batch, so this
                // is the longest text it can embed; the native layer truncates anything longer.
                microBatchTokens = minOf(config.contextTokens, INPUT_TOKENS),
                threads = config.threads,
                embeddingMode = true
            )
        ) {
            "MyMemo could not load the selected local GGUF embedding model."
        }
        val detected = engine.embeddingDimension()
        if (detected > 0) {
            actualDimension = detected
        }
        loaded = true
    }

    private companion object {
        /**
         * Same window as the answer model (was 30 s, RETRIEVAL_SPEC.md): every question embeds the
         * query first, so an embedder freed between two questions made each one reload it. It stays
         * only while both models fit (`keepResident`); otherwise it is still freed before the answer
         * model loads.
         */
        const val DEFAULT_IDLE_UNLOAD_MS = 5 * 60_000L

        /**
         * Longest text embedded in one pass. A chunk is at most `Chunker.TARGET_CHUNK_SIZE` = 400
         * characters, well under this in any script; a search query is a sentence.
         */
        const val INPUT_TOKENS = 512
    }
}
