package app.m0.intelligence.device

/**
 * The memory-relevant shape of a [RuntimeConfig]: which model, at what context and micro-batch.
 * Threads are left out on purpose; they change speed, not footprint, so a benchmark that moves the
 * thread count must not make a poisoned shape look new.
 */
data class ShapeKey(
    val modelId: String,
    val contextTokens: Int,
    val microBatchTokens: Int
) {
    fun encode(): String = "$modelId|$contextTokens|$microBatchTokens"

    companion object {
        /** Parses from the right, so a model id that itself contains `|` survives. */
        fun decode(text: String): ShapeKey? {
            val parts = text.split('|')
            if (parts.size < 3) return null
            val context = parts[parts.size - 2].toIntOrNull() ?: return null
            val microBatch = parts[parts.size - 1].toIntOrNull() ?: return null
            return ShapeKey(parts.dropLast(2).joinToString("|"), context, microBatch)
        }
    }
}

enum class ExitKind { LOW_MEMORY, SIGKILL, OTHER }

/**
 * The newest `ApplicationExitInfo` record, reduced to what the poison decision reads.
 * @param wasCached the process was in the cached (background LRU) state when it died.
 */
data class ExitRecord(
    val timestampMs: Long,
    val kind: ExitKind,
    val wasCached: Boolean
) {
    val isResourceKill: Boolean get() = kind != ExitKind.OTHER
}

/**
 * Remembers which configurations preceded a resource kill, per build fingerprint, so that
 * [RuntimePolicyEngine.select] can refuse to pick them again. A poisoned shape is cleared only by
 * [clear], which the app wires to an explicit user action in Advanced settings, or implicitly by an
 * OS update, because the key includes the fingerprint.
 *
 * Three facts are persisted besides the poison itself:
 * - the shape live in the previous process ([recordLive]), because that is what a kill is blamed on;
 * - whether a generation was in flight ([markGeneration]);
 * - the timestamp of the last exit record already judged, so one death is judged exactly once even
 *   though the profile is rebuilt many times per process.
 */
class PoisonLedger(private val store: DeviceStateStore) {

    fun poisoned(fingerprint: String): Set<ShapeKey> =
        store.get(poisonKey(fingerprint))
            ?.lineSequence()
            ?.mapNotNull(ShapeKey::decode)
            ?.toSet()
            .orEmpty()

    fun poison(fingerprint: String, shape: ShapeKey) {
        val all = poisoned(fingerprint) + shape
        store.put(poisonKey(fingerprint), all.joinToString("\n") { it.encode() })
    }

    /** The explicit user action. Nothing else removes a poisoned shape. */
    fun clear(fingerprint: String) = store.put(poisonKey(fingerprint), null)

    /**
     * The shape the app currently runs, so a later kill can be pinned on it. Null when no model is
     * loaded, so a kill in retrieval-only mode is not blamed on a shape from an earlier run.
     */
    fun recordLive(fingerprint: String, shape: ShapeKey?) {
        val encoded = shape?.encode()
        if (store.get(liveKey(fingerprint)) != encoded) store.put(liveKey(fingerprint), encoded)
    }

    /** Call with true right before a generation starts and false in a `finally` right after it ends. */
    fun markGeneration(active: Boolean) = store.put(KEY_GENERATING, if (active) "1" else null)

    /**
     * Judges the previous process's death, once. Call it before the first selection of a process,
     * before [recordLive] overwrites the previous shape.
     *
     * Poisons the previous live shape when the system reclaimed the process for memory:
     * - `LOW_MEMORY` while the process was not cached (it was visible or doing work), or while a
     *   generation was in flight. A cached process killed for memory is the system's ordinary
     *   housekeeping, not evidence that the configuration was too large, and poisoning on it would
     *   degrade the app permanently for nothing.
     * - `SIGKILL` only while a generation was in flight. Bare SIGKILLs also come from the user
     *   swiping the app away, which is not a verdict on the configuration.
     *
     * @return the shape that was poisoned, or null.
     */
    fun reconcile(fingerprint: String, exit: ExitRecord?): ShapeKey? {
        if (exit == null || exit.timestampMs <= processedTimestamp()) return null
        store.put(KEY_PROCESSED, exit.timestampMs.toString())
        val generating = store.get(KEY_GENERATING) != null
        // The marker belonged to the process that just died; consume it so it cannot leak forward.
        if (generating) store.put(KEY_GENERATING, null)
        val blame = when (exit.kind) {
            ExitKind.LOW_MEMORY -> !exit.wasCached || generating
            ExitKind.SIGKILL -> generating
            ExitKind.OTHER -> false
        }
        if (!blame) return null
        val shape = store.get(liveKey(fingerprint))?.let(ShapeKey::decode) ?: return null
        poison(fingerprint, shape)
        return shape
    }

    private fun processedTimestamp(): Long = store.get(KEY_PROCESSED)?.toLongOrNull() ?: 0L

    private fun poisonKey(fingerprint: String) = "poison.$fingerprint"
    private fun liveKey(fingerprint: String) = "live.$fingerprint"

    private companion object {
        const val KEY_GENERATING = "generating"
        const val KEY_PROCESSED = "exit.processed_ms"
    }
}
