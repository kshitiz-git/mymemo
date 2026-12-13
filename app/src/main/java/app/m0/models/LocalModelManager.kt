package app.m0.models

import android.content.Context
import android.net.Uri
import app.m0.intelligence.inference.Embedder
import app.m0.intelligence.inference.EmbeddingGemmaPrompts
import app.m0.intelligence.inference.Generator
import app.m0.intelligence.inference.LlamaCppLocalEmbedder
import app.m0.intelligence.inference.LlamaCppLocalGenerator
import app.m0.intelligence.inference.LlamaCppLocalReranker
import app.m0.intelligence.inference.LlamaCppModelInspector
import app.m0.intelligence.inference.Reranker
import app.m0.intelligence.lifecycle.ModelResidency
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import app.m0.intelligence.device.DeviceProfile.Companion.MIB
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class LocalModelRole { GENERATOR, EMBEDDER }

data class ImportedGgufModel(
    val id: String,
    val displayName: String,
    val description: String,
    val role: LocalModelRole,
    val fileName: String,
    val sizeBytes: Long,
    val importedAt: Long,
    val embeddingDimension: Int? = null
) {
    init {
        require(displayName.isNotBlank())
        require(fileName.endsWith(GGUF_SUFFIX, ignoreCase = true))
        require(sizeBytes > 0)
        if (role == LocalModelRole.EMBEDDER) require((embeddingDimension ?: 0) > 0)
        if (role == LocalModelRole.GENERATOR) require(embeddingDimension == null)
    }

    companion object {
        const val GGUF_SUFFIX = ".gguf"
    }
}

data class LocalModelManagerState(
    val installedModels: List<ImportedGgufModel> = emptyList(),
    val generatorModelId: String? = null,
    val embedderModelId: String? = null
) {
    val selectedGenerator: ImportedGgufModel?
        get() = installedModels.firstOrNull { it.id == generatorModelId }
    val selectedEmbedder: ImportedGgufModel?
        get() = installedModels.firstOrNull { it.id == embedderModelId }
}

/**
 * Owns models the user explicitly imports into M0. The store is offline-only: assets are copied
 * from Android's document picker into app-private storage before llama.cpp ever sees a path.
 */
class LocalModelManager(
    context: Context,
    /**
     * What the device lets M0 occupy (DeviceProfile.usableBytes), or null when unknown. Only when
     * it is known, and holds both models, may they stay in memory together (DECISIONS 4.6).
     * Declared before [runtimeConfig] so that a trailing lambda still binds to that one.
     */
    private val memoryBudgetBytes: () -> Long? = { null },
    /** The device-selected shape; read fresh on every model load. */
    private val runtimeConfig: () -> RuntimeConfig = { RuntimeConfig.LEGACY_DEFAULT }
) : Closeable {

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val modelDirectory = File(appContext.filesDir, MODELS_DIRECTORY)
    private val lock = Any()
    private val _state = MutableStateFlow(readState())
    val state: StateFlow<LocalModelManagerState> = _state.asStateFlow()

    private var cachedGeneratorId: String? = null
    private var cachedGenerator: LlamaCppLocalGenerator? = null
    private var cachedEmbedderId: String? = null
    private var cachedEmbedder: LlamaCppLocalEmbedder? = null
    private var cachedRerankerFile: File? = null
    private var cachedReranker: LlamaCppLocalReranker? = null

    suspend fun importGguf(
        source: Uri,
        displayName: String,
        role: LocalModelRole,
        description: String = ""
    ): Result<ImportedGgufModel> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanName = displayName.trim().take(MAX_NAME_LENGTH)
            require(cleanName.isNotBlank()) { "Give this model a name before importing it." }
            check(modelDirectory.exists() || modelDirectory.mkdirs()) {
                "MyMemo could not create private model storage."
            }
            val id = "gguf_${UUID.randomUUID()}"
            val finalFile = File(modelDirectory, "$id${ImportedGgufModel.GGUF_SUFFIX}")
            val temporaryFile = File(modelDirectory, "$id.importing")
            try {
                appContext.contentResolver.openInputStream(source)?.use { input ->
                    val magic = ByteArray(GGUF_MAGIC.size)
                    check(input.read(magic) == GGUF_MAGIC.size && magic.contentEquals(GGUF_MAGIC)) {
                        "Choose a valid .gguf model file."
                    }
                    FileOutputStream(temporaryFile).use { output ->
                        output.write(magic)
                        input.copyTo(output, COPY_BUFFER_BYTES)
                        output.fd.sync()
                    }
                } ?: error("Android could not read the selected model file.")
                check(temporaryFile.length() > GGUF_MAGIC.size) { "The selected GGUF is empty." }
                check(temporaryFile.renameTo(finalFile)) { "MyMemo could not finalize the local model import." }
            } catch (failure: Throwable) {
                temporaryFile.delete()
                finalFile.delete()
                throw failure
            }

            val embeddingDimension = if (role == LocalModelRole.EMBEDDER) {
                try {
                    LlamaCppModelInspector(appContext).embeddingDimension(finalFile)
                } catch (failure: Throwable) {
                    finalFile.delete()
                    throw failure
                }
            } else {
                null
            }
            val imported = ImportedGgufModel(
                id = id,
                displayName = cleanName,
                description = description.trim().take(MAX_DESCRIPTION_LENGTH),
                role = role,
                fileName = finalFile.name,
                sizeBytes = finalFile.length(),
                importedAt = System.currentTimeMillis(),
                embeddingDimension = embeddingDimension
            )
            synchronized(lock) {
                val nextState = _state.value.copy(
                    installedModels = (_state.value.installedModels + imported)
                        .sortedByDescending(ImportedGgufModel::importedAt)
                )
                persist(nextState)
                _state.value = nextState
            }
            imported
        }
    }

    /**
     * Adopts default models placed in the app-specific external directory
     * (`/sdcard/Android/data/<package>/files/models/`, written by `scripts/install-phone.ps1` or
     * `adb push`; no storage permission is needed). Each file is moved into private storage and the
     * source is removed, so exactly one copy exists on the phone. Weights are never packaged in the
     * APK: that kept a second, undeletable 1.08 GB copy and made installs fail on small phones.
     */
    suspend fun provisionSideloadedModels(): List<ImportedGgufModel> = withContext(Dispatchers.IO) {
        // A copy cut short (app killed or force-stopped mid-copy) leaves "<name>.copying" behind and
        // nothing else ever reads it; on a nearly full phone that is up to 1 GB lost. This runs once
        // per process at start, before any new copy, so every such file here is an orphan.
        modelDirectory.listFiles { file -> file.name.endsWith(".copying") }?.forEach { it.delete() }
        val sourceDirectory = appContext.getExternalFilesDir(SIDELOAD_DIRECTORY)
            ?: return@withContext emptyList()
        val sideloaded = sourceDirectory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(ImportedGgufModel.GGUF_SUFFIX, ignoreCase = true) }
            .orEmpty()
        if (sideloaded.isEmpty()) return@withContext emptyList()

        check(modelDirectory.exists() || modelDirectory.mkdirs()) {
            "MyMemo could not create private model storage."
        }

        val newlyProvisioned = mutableListOf<ImportedGgufModel>()
        for (sourceFile in sideloaded) {
            val assetFileName = sourceFile.name
            if (assetFileName.contains(RERANKER_NAME_MARKER, ignoreCase = true)) {
                // Not an answer or embedding model, so it must never reach the role logic below,
                // which would take any other GGUF for the answer model.
                adoptReranker(sourceFile)
                continue
            }
            val role = if (assetFileName.contains("embed", ignoreCase = true)) {
                LocalModelRole.EMBEDDER
            } else {
                LocalModelRole.GENERATOR
            }
            val id = if (role == LocalModelRole.EMBEDDER) "bundled_embeddinggemma" else "bundled_gemma_3_1b"
            val targetFile = File(modelDirectory, assetFileName)
            val minExpectedSize = if (role == LocalModelRole.GENERATOR) 500_000_000L else 150_000_000L
            if (sourceFile.length() < minExpectedSize || !sourceFile.hasGgufMagic()) {
                // An interrupted adb push leaves a short file; it stays for the next push to replace.
                continue
            }
            if (!moveIntoPlace(sourceFile, targetFile)) continue

            val dimension = if (role == LocalModelRole.EMBEDDER) {
                runCatching {
                    LlamaCppModelInspector(appContext).embeddingDimension(targetFile)
                }.getOrNull() ?: 768
            } else null

            val existing = _state.value.installedModels.firstOrNull { it.id == id || it.fileName == assetFileName }
            // A new default answer model pushed over the old one replaces it; before, the new file
            // was copied in and never used while the old one kept serving. Only the generator: an
            // embedder file swap under the same id would mix two models' vectors in one index.
            if (existing != null && role == LocalModelRole.GENERATOR && existing.fileName != assetFileName) {
                val replaced = existing.copy(
                    fileName = targetFile.name,
                    sizeBytes = targetFile.length(),
                    importedAt = System.currentTimeMillis()
                )
                synchronized(lock) {
                    val current = _state.value
                    val nextState = current.copy(
                        installedModels = current.installedModels.map { if (it.id == existing.id) replaced else it }
                    ).normalized()
                    persist(nextState)
                    _state.value = nextState
                    clearRuntimeFor(LocalModelRole.GENERATOR)
                }
                File(modelDirectory, existing.fileName).delete()
                android.util.Log.i("LocalModelManager", "Default answer model replaced by ${targetFile.name}")
                continue
            }
            if (existing != null) {
                if (role == LocalModelRole.EMBEDDER && existing.embeddingDimension != (dimension ?: 768)) {
                    val updated = existing.copy(embeddingDimension = dimension ?: 768)
                    synchronized(lock) {
                        val current = _state.value
                        val nextState = current.copy(
                            installedModels = current.installedModels.map { if (it.id == existing.id) updated else it }
                        ).normalized()
                        persist(nextState)
                        _state.value = nextState
                    }
                }
                continue
            }

            val displayName = if (role == LocalModelRole.GENERATOR) {
                "Gemma 3 1B IT (Default)"
            } else {
                "EmbeddingGemma 300M (Default)"
            }

            val imported = ImportedGgufModel(
                id = id,
                displayName = displayName,
                description = "Default model installed alongside MyMemo Personal.",
                role = role,
                fileName = targetFile.name,
                sizeBytes = targetFile.length(),
                importedAt = System.currentTimeMillis(),
                embeddingDimension = dimension
            )
            newlyProvisioned.add(imported)
        }

        if (newlyProvisioned.isNotEmpty()) {
            synchronized(lock) {
                val current = _state.value
                val updatedList = (current.installedModels + newlyProvisioned).distinctBy { it.id }
                val newGenId = current.generatorModelId ?: newlyProvisioned.firstOrNull { it.role == LocalModelRole.GENERATOR }?.id
                val newEmbId = current.embedderModelId ?: newlyProvisioned.firstOrNull { it.role == LocalModelRole.EMBEDDER }?.id
                val nextState = current.copy(
                    installedModels = updatedList,
                    generatorModelId = newGenId,
                    embedderModelId = newEmbId
                ).normalized()
                persist(nextState)
                _state.value = nextState
            }
        }
        newlyProvisioned
    }

    /**
     * Moves [sourceFile] to [targetFile] through a temporary name, so a half-copied model is never
     * seen under its real name, and removes the source. External and private storage are different
     * filesystems on most devices, so the rename usually fails and the copy path runs. False when it
     * failed; the short file is cleaned up and the source stays for the next attempt.
     */
    private fun moveIntoPlace(sourceFile: File, targetFile: File): Boolean {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.copying")
        return try {
            if (!sourceFile.renameTo(tempFile)) {
                sourceFile.inputStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output, COPY_BUFFER_BYTES)
                        output.fd.sync()
                    }
                }
            }
            targetFile.delete()
            check(tempFile.renameTo(targetFile)) { "Failed to move the model into place." }
            sourceFile.delete()
            true
        } catch (t: Throwable) {
            tempFile.delete()
            false
        }
    }

    /**
     * Takes a sideloaded reranker GGUF (a file with "rerank" in its name) into private storage. It is
     * not registered as an answer or embedding model and does not appear in the model list: it is
     * found by name in [activeReranker]. A newer file replaces an older reranker, so exactly one is
     * kept. A file too small to be a model, or without the GGUF magic, is left for the next push.
     */
    private fun adoptReranker(sourceFile: File) {
        if (sourceFile.length() < MIN_RERANKER_BYTES || !sourceFile.hasGgufMagic()) return
        val targetFile = File(modelDirectory, sourceFile.name)
        val older = rerankerFiles().filter { it != targetFile }
        if (!moveIntoPlace(sourceFile, targetFile)) return
        synchronized(lock) {
            cachedReranker?.close()
            cachedReranker = null
            cachedRerankerFile = null
        }
        older.forEach { it.delete() }
        android.util.Log.i("LocalModelManager", "Reranker model installed: ${targetFile.name}")
    }

    private fun rerankerFiles(): List<File> = modelDirectory.listFiles()?.filter {
        it.isFile && it.canRead() &&
            it.name.endsWith(ImportedGgufModel.GGUF_SUFFIX, ignoreCase = true) &&
            it.name.contains(RERANKER_NAME_MARKER, ignoreCase = true) &&
            // A file the runtime already found unusable; a newer sideload replaces it.
            !app.m0.intelligence.inference.incompatibleMarker(it).exists()
    }.orEmpty()

    /**
     * The optional cross-encoder reranker, or null when no reranker GGUF is in the models directory,
     * which is how a phone without one behaves exactly as before. Nothing is downloaded: the file
     * arrives like the other default models, through `scripts/push-models.ps1` (see
     * [provisionSideloadedModels]).
     */
    fun activeReranker(): Reranker? = synchronized(lock) {
        val file = rerankerFiles().maxByOrNull { it.lastModified() }
        if (file == null) {
            cachedReranker?.close()
            cachedReranker = null
            cachedRerankerFile = null
            return null
        }
        if (cachedRerankerFile != file) {
            cachedReranker?.close()
            cachedReranker = LlamaCppLocalReranker(appContext, file, file.nameWithoutExtension, runtimeConfig)
            cachedRerankerFile = file
        }
        cachedReranker
    }

    fun select(modelId: String, role: LocalModelRole) {
        synchronized(lock) {
            val model = _state.value.installedModels.firstOrNull { it.id == modelId }
                ?: error("That local model is no longer installed.")
            check(model.role == role) { "This model cannot be selected for the requested role." }
            val nextState = when (role) {
                LocalModelRole.GENERATOR -> _state.value.copy(generatorModelId = model.id)
                LocalModelRole.EMBEDDER -> _state.value.copy(embedderModelId = model.id)
            }
            clearRuntimeFor(role)
            persist(nextState)
            _state.value = nextState
        }
    }

    fun activeGenerator(): Generator? = synchronized(lock) {
        val selected = _state.value.selectedGenerator ?: return null
        val file = installedFile(selected) ?: return null
        if (cachedGeneratorId != selected.id) {
            cachedGenerator?.close()
            cachedGenerator = LlamaCppLocalGenerator(
                appContext, file, selected.id, runtimeConfig,
                beforeLoad = { if (!bothFitInMemory()) releaseEmbedderRuntime() }
            )
            cachedGeneratorId = selected.id
        }
        cachedGenerator
    }

    /**
     * Loads the answer model and, when [systemPrefix] is given, reads that start of the system prompt
     * into the empty KV cache so the first question after it skips those tokens. Both steps are
     * best effort: a failure leaves the model to load on the first question, as before.
     */
    suspend fun warmUpGenerator(systemPrefix: String? = null) = withContext(Dispatchers.IO) {
        val generator = activeGenerator() as? LlamaCppLocalGenerator
        runCatching {
            generator?.preload()
            if (!systemPrefix.isNullOrBlank()) generator?.prewarm(systemPrefix)
        }
    }

    /**
     * Frees the embedding model's weights once indexing is finished. The answer model is the one
     * the reader waits on, and on a small device the two do not fit in memory together.
     */
    suspend fun releaseEmbedderRuntime() {
        val embedder = synchronized(lock) { cachedEmbedder }
        runCatching { embedder?.releaseRuntime() }
    }

    /** Frees the answer model's weights, context and KV cache; the next answer reloads it. */
    suspend fun releaseGeneratorRuntime() {
        val generator = synchronized(lock) { cachedGenerator }
        runCatching { generator?.releaseRuntime() }
    }

    /**
     * Frees both models: Android's onTrimMemory and the app leaving the foreground (DECISIONS 4.6).
     * An answer in progress finishes first, because this waits for the model's lock.
     */
    suspend fun releaseAllRuntimes() {
        releaseEmbedderRuntime()
        releaseGeneratorRuntime()
    }

    /**
     * True only when the device budget is known and holds the answer model, at the geometry read
     * from its GGUF, and the embedder together. Anything unknown, including an answer model that has
     * not loaded yet, answers no, and the models then take turns.
     */
    /** Bytes the loaded answer and embedding models hold now (the reranker never stays loaded). */
    fun residentModelBytes(): Long {
        val (generator, embedder) = synchronized(lock) { cachedGenerator to cachedEmbedder }
        return (generator?.residentBytes() ?: 0L) + (embedder?.residentBytes() ?: 0L)
    }

    private fun bothFitInMemory(): Boolean {
        val (generator, embedder) = synchronized(lock) { cachedGenerator to cachedEmbedder }
        if (generator == null || embedder == null) return false
        val budget = memoryBudgetBytes()
        val generatorCost = generator.memoryCost(RuntimePolicyEngine.DEFAULT_APP_OVERHEAD_BYTES)
        val embedderBytes = embedder.memoryBytes()
        val fits = ModelResidency.bothFit(budget, generatorCost, embedderBytes)
        // Sizes only, one line per load decision, to compare the start-time budget with live memory.
        val live = android.app.ActivityManager.MemoryInfo().also {
            (appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it)
        }
        android.util.Log.i(
            "LocalModelManager",
            "residency: fits=$fits budgetMiB=${budget?.div(MIB)} generatorMiB=${generatorCost?.totalBytes?.div(MIB)} " +
                "embedderMiB=${embedderBytes / MIB} liveAvailMiB=${live.availMem / MIB} thresholdMiB=${live.threshold / MIB}"
        )
        return fits
    }

    fun activeEmbedder(): Embedder? = synchronized(lock) {
        val selected = _state.value.selectedEmbedder ?: return null
        val file = installedFile(selected) ?: return null
        if (cachedEmbedderId != selected.id) {
            cachedEmbedder?.close()
            val dim = (selected.embeddingDimension ?: 768).let { if (it == 256) 768 else it }
            cachedEmbedder = LlamaCppLocalEmbedder(
                context = appContext,
                modelFile = file,
                modelId = selected.id,
                declaredDimension = dim,
                runtimeConfig = runtimeConfig,
                beforeLoad = { if (!bothFitInMemory()) releaseGeneratorRuntime() },
                keepResident = { bothFitInMemory() },
                usesGemmaPrompts = EmbeddingGemmaPrompts.appliesTo(file.name, selected.id)
            )
            cachedEmbedderId = selected.id
        }
        cachedEmbedder
    }

    /** The loaded answer model's real layer/head/vocab geometry, or null if it will not load. */
    suspend fun generatorGeometry(): IntArray? {
        val generator = activeGenerator() as? LlamaCppLocalGenerator ?: return null
        return runCatching { generator.modelGeometry() }.getOrNull()
    }

    /** The answer model's file on disk, so the device budget can be computed from its real size. */
    fun activeGeneratorFile(): File? = synchronized(lock) {
        _state.value.selectedGenerator?.let(::installedFile)
    }

    /** Used only by the explicit user-owned data reset operation. */
    fun clearImportedModels() {
        synchronized(lock) {
            close()
            if (modelDirectory.exists()) {
                modelDirectory.listFiles()?.forEach { file ->
                    check(file.parentFile?.canonicalFile == modelDirectory.canonicalFile) {
                        "Refusing to remove a model outside MyMemo storage."
                    }
                    check(file.delete() || !file.exists()) { "MyMemo could not remove ${file.name}." }
                }
                check(modelDirectory.delete() || !modelDirectory.exists()) {
                    "MyMemo could not remove its empty model directory."
                }
            }
            val cleared = LocalModelManagerState()
            persist(cleared)
            _state.value = cleared
        }
    }

    override fun close() {
        synchronized(lock) {
            cachedGenerator?.close()
            cachedGenerator = null
            cachedGeneratorId = null
            cachedEmbedder?.close()
            cachedEmbedder = null
            cachedEmbedderId = null
            cachedReranker?.close()
            cachedReranker = null
            cachedRerankerFile = null
        }
    }

    private fun clearRuntimeFor(role: LocalModelRole) {
        when (role) {
            LocalModelRole.GENERATOR -> {
                cachedGenerator?.close()
                cachedGenerator = null
                cachedGeneratorId = null
            }
            LocalModelRole.EMBEDDER -> {
                cachedEmbedder?.close()
                cachedEmbedder = null
                cachedEmbedderId = null
            }
        }
    }

    private fun installedFile(model: ImportedGgufModel): File? {
        val target = File(modelDirectory, model.fileName)
        return target.takeIf { it.isFile && it.canRead() }
    }

    private fun readState(): LocalModelManagerState = runCatching {
        val root = JSONObject(preferences.getString(STATE_KEY, "{}") ?: "{}")
        var needsResave = false
        val models = root.optJSONArray("models")?.toModels().orEmpty().map { model ->
            if (model.role == LocalModelRole.EMBEDDER && (model.embeddingDimension == null || model.embeddingDimension == 256)) {
                needsResave = true
                model.copy(embeddingDimension = 768)
            } else {
                model
            }
        }
        val state = LocalModelManagerState(
            installedModels = models.filter { installedFile(it) != null },
            generatorModelId = root.optString("generator").ifBlank { null },
            embedderModelId = root.optString("embedder").ifBlank { null }
        ).normalized()
        if (needsResave) {
            persist(state)
        }
        state
    }.getOrDefault(LocalModelManagerState())

    private fun persist(state: LocalModelManagerState) {
        val normalized = state.normalized()
        val root = JSONObject()
            .put("generator", normalized.generatorModelId)
            .put("embedder", normalized.embedderModelId)
            .put("models", JSONArray().apply { normalized.installedModels.forEach { put(it.toJson()) } })
        check(preferences.edit().putString(STATE_KEY, root.toString()).commit()) {
            "MyMemo could not save the local model selection."
        }
    }

    private fun LocalModelManagerState.normalized(): LocalModelManagerState = copy(
        generatorModelId = selectedGenerator?.takeIf { it.role == LocalModelRole.GENERATOR }?.id,
        embedderModelId = selectedEmbedder?.takeIf { it.role == LocalModelRole.EMBEDDER }?.id
    )

    private fun ImportedGgufModel.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", displayName)
        .put("description", description)
        .put("role", role.name)
        .put("file", fileName)
        .put("size", sizeBytes)
        .put("imported", importedAt)
        .put("dimension", embeddingDimension)

    private fun JSONArray.toModels(): List<ImportedGgufModel> = buildList {
        for (index in 0 until length()) {
            val item = optJSONObject(index) ?: continue
            runCatching {
                ImportedGgufModel(
                    id = item.getString("id"),
                    displayName = item.getString("name"),
                    description = item.optString("description"),
                    role = LocalModelRole.valueOf(item.getString("role")),
                    fileName = item.getString("file"),
                    sizeBytes = item.getLong("size"),
                    importedAt = item.getLong("imported"),
                    embeddingDimension = item.takeIf { !it.isNull("dimension") }?.getInt("dimension")
                )
            }.getOrNull()?.let(::add)
        }
    }

    private fun File.hasGgufMagic(): Boolean = runCatching {
        inputStream().use { input ->
            val magic = ByteArray(GGUF_MAGIC.size)
            input.read(magic) == GGUF_MAGIC.size && magic.contentEquals(GGUF_MAGIC)
        }
    }.getOrDefault(false)

    private companion object {
        const val PREFERENCES = "m0_local_models_v1"
        const val STATE_KEY = "state"
        const val MODELS_DIRECTORY = "local_models"
        const val MAX_NAME_LENGTH = 96
        const val MAX_DESCRIPTION_LENGTH = 300
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val SIDELOAD_DIRECTORY = "models"

        /** A file name containing this is a reranker: jina-reranker-v1-tiny-en, bge-reranker-v2-m3. */
        const val RERANKER_NAME_MARKER = "rerank"

        /** The smallest published reranker GGUF is ~32 MB; anything under this is a cut-off push. */
        const val MIN_RERANKER_BYTES = 10_000_000L
        val GGUF_MAGIC = "GGUF".toByteArray(StandardCharsets.US_ASCII)
    }
}
