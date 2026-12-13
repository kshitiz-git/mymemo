package app.m0.intelligence.lifecycle

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Frees a model that has sat unused for [idleMs] (DECISIONS 4.6: release on idle).
 *
 * The owner calls [markUsed] whenever the model is about to be used and again when it has finished,
 * and supplies [release], which does the unloading. One watcher coroutine runs while the model may
 * be loaded; [markUsed] only moves a timestamp, so calling it once per embedded chunk is cheap.
 *
 * [release] runs under whatever lock the owner uses for the model, so it must call [isIdle] again
 * inside that lock: a use that began while the release was waiting for the lock has to win.
 */
class ModelLifecycle(
    private val scope: CoroutineScope,
    private val idleMs: Long,
    private val onError: (Throwable) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val release: suspend () -> Unit
) {
    private val lock = Any()
    private var lastUsedAt = clock()
    private var watching = false

    fun markUsed() {
        synchronized(lock) {
            lastUsedAt = clock()
            if (watching) return
            watching = true
        }
        scope.launch { watch() }
    }

    /** True when nothing has used the model for [idleMs]. */
    fun isIdle(): Boolean = synchronized(lock) { clock() - lastUsedAt >= idleMs }

    private suspend fun watch() {
        var finished = false
        try {
            while (true) {
                val remaining = synchronized(lock) { idleMs - (clock() - lastUsedAt) }
                if (remaining > 0) {
                    delay(remaining)
                    continue
                }
                try {
                    release()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    onError(failure)
                }
                // Stop watching only if still idle, and clear the flag in the same step, so a
                // markUsed that lands between the two cannot be left without a watcher.
                synchronized(lock) {
                    if (clock() - lastUsedAt >= idleMs) {
                        watching = false
                        finished = true
                    }
                }
                if (finished) return
            }
        } finally {
            if (!finished) synchronized(lock) { watching = false }
        }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
