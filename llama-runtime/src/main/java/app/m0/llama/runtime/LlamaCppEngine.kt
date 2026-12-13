package app.m0.llama.runtime

import android.content.Context
import java.io.Closeable
import java.io.File

/**
 * Minimal Kotlin boundary over M0's llama.cpp JNI bridge. It deliberately accepts filesystem
 * paths only: SAF imports are copied into app-private model storage before this engine is called.
 */
class LlamaCppEngine(context: Context) : Closeable {

    private var nativeHandle: Long = 0L

    init {
        System.loadLibrary("m0_llama")
        nativeHandle = nativeCreate(context.applicationInfo.nativeLibraryDir)
        check(nativeHandle != 0L) { "Could not create the local model engine." }
    }

    /**
     * [contextSize], [microBatchTokens] and [threads] come from the caller's device policy. Passing
     * 0 for the last two lets the native layer fall back to its own conservative default, which is
     * only correct for the model-inspection path where no policy exists yet; the native layer also
     * raises a context below its own minimum. [microBatchTokens] doubles as the n_batch of the
     * context, and an embedding load needs it to cover the longest input. [temperature] of 0 keeps
     * llama.cpp's own sampling default.
     */
    fun load(
        modelFile: File,
        contextSize: Int,
        microBatchTokens: Int = 0,
        threads: Int = 0,
        /** Threads for reading the prompt; 0 = same as [threads]. */
        batchThreads: Int = 0,
        embeddingMode: Boolean = false,
        temperature: Float = 0f,
        /** Load a cross-encoder reranker: one relevance score per (question, passage) pair. */
        rankPooling: Boolean = false
    ): Boolean {
        checkOpen()
        require(modelFile.isFile && modelFile.canRead()) { "Local model file is not readable." }
        return nativeLoad(
            nativeHandle,
            modelFile.absolutePath,
            contextSize,
            microBatchTokens,
            threads,
            batchThreads,
            embeddingMode,
            rankPooling,
            temperature
        )
    }

    /**
     * Prefills the prompt and leaves the engine ready to emit tokens. [priorTurns] is a flat
     * [role, text, role, text, …] list of earlier messages in the same chat. The native KV cache
     * survives between calls, so only the part of the prompt that differs from the previous one is
     * decoded; a [load] or [unload] always starts from an empty cache.
     */
    fun beginGeneration(
        systemPrompt: String,
        userPrompt: String,
        priorTurns: Array<String> = emptyArray()
    ): Boolean {
        checkOpen()
        return nativeBeginGeneration(nativeHandle, systemPrompt, userPrompt, priorTurns)
    }

    /**
     * Reads [systemPrefix], the start of the system prompt that every question shares, into an empty
     * KV cache so that the first [beginGeneration] after it decodes only what follows. Does nothing
     * when the cache already holds a conversation: that is worth more than the prefix. Returns the
     * number of tokens read, or 0 when nothing was done or the read failed (the cache is then empty).
     */
    fun prewarm(systemPrefix: String): Int {
        checkOpen()
        return nativePrewarm(nativeHandle, systemPrefix)
    }

    /**
     * Writes the KV cache (sequence 0) and its tokens to [file] so [loadPrefixState] can bring them
     * back after an unload without decoding them again. Only an idle, non-empty cache is written.
     * Returns the tokens written, 0 if nothing was written.
     */
    fun savePrefixState(file: java.io.File): Int {
        checkOpen()
        return nativeSavePrefixState(nativeHandle, file.absolutePath)
    }

    /**
     * Restores a state written by [savePrefixState] into an empty cache. The caller must key [file]
     * by model file, context shape and prefix text: a state from another model or shape is invalid.
     * Returns the tokens restored, 0 if none (the cache is then empty).
     */
    fun loadPrefixState(file: java.io.File): Int {
        checkOpen()
        return if (file.isFile) nativeLoadPrefixState(nativeHandle, file.absolutePath) else 0
    }

    /**
     * [prompt tokens, tokens taken from the KV cache instead of decoded] for the last successful
     * [beginGeneration], or null when there has been none since the last load. Safe to call from a
     * `finally` block: it never throws for a closed engine.
     */
    fun lastPrefill(): IntArray? =
        if (nativeHandle == 0L) null else nativeLastPrefill(nativeHandle)

    /** The next piece of the answer, or null once the model has stopped. */
    fun nextToken(): String? {
        checkOpen()
        return nativeNextToken(nativeHandle)
    }

    fun stopGeneration() {
        if (nativeHandle != 0L) nativeStopGeneration(nativeHandle)
    }

    /**
     * Returns the model's normalized pooled embedding. The file must have been loaded with
     * [embeddingMode] enabled; a generative GGUF is never silently treated as a search model.
     */
    fun embed(text: String): FloatArray {
        checkOpen()
        require(text.isNotBlank()) { "Text is required for a local embedding." }
        return nativeEmbed(nativeHandle, text)
    }

    /**
     * One raw relevance score per entry of [documents] for [query], in order (higher is more
     * relevant), from a cross-encoder reranker GGUF. The file must have been loaded with
     * [embeddingMode] enabled; a model that is not a single-score reranker throws, and so does a
     * pair the model could not score, so the caller can fall back to the order it already has.
     * Separate from [embed] and from generation: nothing here changes either.
     */
    fun rerank(query: String, documents: List<String>): FloatArray {
        checkOpen()
        require(query.isNotBlank()) { "A question is required for reranking." }
        require(documents.isNotEmpty()) { "Passages are required for reranking." }
        return nativeRerank(nativeHandle, query, documents.toTypedArray())
    }

    /**
     * [layers, kvHeads, headDim, vocabSize] from the loaded GGUF, or null when nothing is loaded.
     * These decide the real memory cost of a context size, so the budget stops guessing after the
     * first load of a given model.
     */
    fun modelGeometry(): IntArray? {
        checkOpen()
        return nativeModelGeometry(nativeHandle)?.takeIf { it.size == 4 && it.all { value -> value > 0 } }
    }

    /** The native GGUF output width after an embedding-mode load. */
    fun embeddingDimension(): Int {
        checkOpen()
        return nativeEmbeddingDimension(nativeHandle)
    }

    fun unload() {
        if (nativeHandle != 0L) nativeUnload(nativeHandle)
    }

    override fun close() {
        if (nativeHandle != 0L) {
            nativeDestroy(nativeHandle)
            nativeHandle = 0L
        }
    }

    private fun checkOpen() {
        check(nativeHandle != 0L) { "The local model engine has already been closed." }
    }

    private external fun nativeCreate(nativeLibDirectory: String): Long
    private external fun nativeLoad(
        handle: Long,
        modelPath: String,
        requestedContextSize: Int,
        requestedMicroBatch: Int,
        requestedThreads: Int,
        requestedBatchThreads: Int,
        embeddingMode: Boolean,
        rankPooling: Boolean,
        temperature: Float
    ): Boolean
    private external fun nativeBeginGeneration(
        handle: Long,
        systemPrompt: String,
        userPrompt: String,
        priorTurns: Array<String>
    ): Boolean
    private external fun nativePrewarm(handle: Long, systemPrefix: String): Int
    private external fun nativeSavePrefixState(handle: Long, path: String): Int
    private external fun nativeLoadPrefixState(handle: Long, path: String): Int
    private external fun nativeLastPrefill(handle: Long): IntArray?
    private external fun nativeNextToken(handle: Long): String?
    private external fun nativeStopGeneration(handle: Long)
    private external fun nativeEmbed(handle: Long, text: String): FloatArray
    private external fun nativeEmbeddingDimension(handle: Long): Int
    private external fun nativeRerank(handle: Long, query: String, documents: Array<String>): FloatArray
    private external fun nativeModelGeometry(handle: Long): IntArray?
    private external fun nativeUnload(handle: Long)
    private external fun nativeDestroy(handle: Long)
}
