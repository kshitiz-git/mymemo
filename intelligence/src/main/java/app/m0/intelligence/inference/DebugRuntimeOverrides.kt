package app.m0.intelligence.inference

import android.content.Context
import android.content.pm.ApplicationInfo
import app.m0.intelligence.device.RuntimeConfig
import java.io.File
import java.util.Properties

/**
 * Lets a developer try runtime shapes on a real phone without a rebuild, in debuggable builds only:
 * `adb shell run-as <package> sh -c 'echo batch_threads=8 > files/debug_runtime.properties'`.
 * Keys: threads, batch_threads, micro_batch. Read on every model load; a release build ignores the
 * file entirely. Exists to measure prefill speed per setting, then bake the winner into the policy.
 */
internal class DebugRuntimeOverrides(context: Context) {

    private val file: File? = context.takeIf {
        it.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }?.let { File(it.filesDir, FILE_NAME) }

    fun applyTo(config: RuntimeConfig): RuntimeConfig {
        val values = file?.takeIf(File::isFile)?.let { source ->
            runCatching { Properties().apply { source.inputStream().use(::load) } }.getOrNull()
        } ?: return config
        return parse(values, config).also {
            if (it != config) {
                android.util.Log.i(
                    "DebugRuntimeOverrides",
                    "debug override: threads=${it.threads} batchThreads=${it.batchThreads} microBatch=${it.microBatchTokens}"
                )
            }
        }
    }

    companion object {
        const val FILE_NAME = "debug_runtime.properties"

        /** Pure: positive integers in range only; anything else leaves the policy's value. */
        internal fun parse(values: Properties, config: RuntimeConfig): RuntimeConfig {
            fun int(key: String, range: IntRange): Int? =
                values.getProperty(key)?.trim()?.toIntOrNull()?.takeIf { it in range }
            return config.copy(
                threads = int("threads", 1..8) ?: config.threads,
                batchThreads = int("batch_threads", 1..8) ?: config.batchThreads,
                microBatchTokens = int("micro_batch", 16..512)?.coerceAtMost(config.contextTokens)
                    ?: config.microBatchTokens
            )
        }
    }
}
