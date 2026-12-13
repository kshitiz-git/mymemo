package app.m0.intelligence.inference

import android.content.Context
import app.m0.llama.runtime.LlamaCppEngine
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads a GGUF's real embedding width once during import, so the UI never asks the owner to guess it. */
class LlamaCppModelInspector(context: Context) {
    private val appContext = context.applicationContext

    suspend fun embeddingDimension(modelFile: File): Int = withContext(Dispatchers.Default) {
        LlamaCppEngine(appContext).use { engine ->
            // Only the vector width is read, so the context is the smallest the native layer allows.
            check(engine.load(modelFile, contextSize = 0, embeddingMode = true)) {
                "MyMemo could not load this GGUF as an embedding model."
            }
            engine.embeddingDimension().also { dimension ->
                check(dimension > 0) { "This GGUF does not expose a valid embedding dimension." }
            }
        }
    }
}
