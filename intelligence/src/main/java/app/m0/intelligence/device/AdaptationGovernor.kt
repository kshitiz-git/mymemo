package app.m0.intelligence.device

/**
 * How hard the phone is pushing back right now, 0 to 3 as in the spec: 0 comfortable, 1 watch,
 * 2 reduce, 3 emergency. A missing input scores 0, never "bad"; otherwise every phone without a
 * thermal HAL would run permanently degraded.
 */
data class Pressure(val score: Int, val cause: String) {
    companion object {
        val NONE = Pressure(0, "")

        // ComponentCallbacks2 levels, restated so this file needs no Android import.
        private const val TRIM_MEMORY_RUNNING_LOW = 10
        private const val TRIM_MEMORY_RUNNING_CRITICAL = 15

        /**
         * `ComponentCallbacks2` also delivers levels 20 and up (UI hidden, background, moderate,
         * complete). Those mean "you left the screen" or "you are in the cached list", not "you are
         * running out of memory", and treating them as pressure would downgrade the model every time
         * the user switched apps. Only the two RUNNING levels count.
         */
        fun fromTrimLevel(level: Int): Pressure = when (level) {
            TRIM_MEMORY_RUNNING_CRITICAL -> Pressure(3, "Device is critically low on memory")
            TRIM_MEMORY_RUNNING_LOW -> Pressure(2, "Device is low on memory")
            else -> NONE
        }

        fun of(profile: DeviceProfile): Pressure = when {
            profile.memoryLow -> Pressure(2, "Device is low on memory")
            profile.thermalPressure -> Pressure(2, "Phone is getting warm")
            profile.powerPressure -> Pressure(1, "Battery saver is on")
            else -> NONE
        }
    }
}

/**
 * Decides, from a stream of [Pressure] samples, when the live config should shrink or grow. Pure:
 * time is passed in, nothing is read from the device, so the hysteresis is a JVM test.
 *
 * Hysteresis is mandatory because reacting to one sample oscillates, and oscillation on a model
 * runtime means reloading hundreds of megabytes, which is worse than either state:
 * - score 2 must repeat [badSamplesToReduce] times in a row before the config shrinks;
 * - score 3 (the OS saying it is about to kill us) shrinks at once;
 * - growing back needs [quietBeforeUpgradeMs] of unbroken score 0, then at most one step per
 *   [upgradeCooldownMs], and never above the config selected at launch (the caller enforces that
 *   by passing `canUpgrade = false` when it is already there).
 */
class AdaptationGovernor(
    private val badSamplesToReduce: Int = 2,
    private val reduceCooldownMs: Long = 60_000L,
    private val quietBeforeUpgradeMs: Long = 10 * 60_000L,
    private val upgradeCooldownMs: Long = 10 * 60_000L
) {
    enum class Action { NONE, REDUCE, UPGRADE }

    private var consecutiveBad = 0
    private var quietSinceMs: Long? = null
    private var lastReduceMs = Long.MIN_VALUE / 2
    private var lastChangeMs = Long.MIN_VALUE / 2

    @Synchronized
    fun onSample(nowMs: Long, pressure: Pressure, canUpgrade: Boolean): Action {
        when {
            pressure.score >= 3 -> {
                quietSinceMs = null
                consecutiveBad = 0
                return reduceIfAllowed(nowMs)
            }
            pressure.score == 2 -> {
                quietSinceMs = null
                consecutiveBad++
                return if (consecutiveBad >= badSamplesToReduce) reduceIfAllowed(nowMs) else Action.NONE
            }
            pressure.score == 1 -> {
                // Worth watching, not worth acting on, and not quiet enough to grow either.
                quietSinceMs = null
                consecutiveBad = 0
                return Action.NONE
            }
        }
        consecutiveBad = 0
        val quietSince = quietSinceMs ?: nowMs.also { quietSinceMs = it }
        if (canUpgrade &&
            nowMs - quietSince >= quietBeforeUpgradeMs &&
            nowMs - lastChangeMs >= upgradeCooldownMs
        ) {
            lastChangeMs = nowMs
            quietSinceMs = nowMs
            return Action.UPGRADE
        }
        return Action.NONE
    }

    /** A fresh selection replaced the live config, so the quiet clock and the bad streak restart. */
    @Synchronized
    fun reset(nowMs: Long) {
        consecutiveBad = 0
        quietSinceMs = nowMs
        lastChangeMs = nowMs
    }

    private fun reduceIfAllowed(nowMs: Long): Action {
        if (nowMs - lastReduceMs < reduceCooldownMs) return Action.NONE
        lastReduceMs = nowMs
        lastChangeMs = nowMs
        consecutiveBad = 0
        return Action.REDUCE
    }
}
