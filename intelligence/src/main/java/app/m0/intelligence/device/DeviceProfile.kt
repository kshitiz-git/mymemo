package app.m0.intelligence.device

/**
 * What this phone actually is, right now. Every field is read from a real Android API — nothing here
 * is inferred from a model name or a marketing tier.
 *
 * Volatile fields (memory, thermal, battery, storage) are re-read on demand; the rest is cached
 * against [fingerprint] and thrown away when the OS or the app changes underneath it.
 */
data class DeviceProfile(
    val fingerprint: String,
    val sdkInt: Int,
    val abis: List<String>,
    val socManufacturer: String?,
    val socModel: String?,
    val performanceClass: Int,
    val cores: Int,
    val totalRamBytes: Long,
    val availRamBytes: Long,
    val memoryThresholdBytes: Long,
    val memoryLow: Boolean,
    val isLowRamDevice: Boolean,
    val usableStorageBytes: Long,
    val thermalStatus: Int,
    val thermalHeadroom: Float?,
    val charging: Boolean,
    val batteryPercent: Int,
    val powerSaveMode: Boolean,
    val lastExitWasResourceKill: Boolean,
    /** `ActivityManager.getLargeMemoryClass()`: bounds the Java heap only, never a memory-mapped model. */
    val javaHeapLimitMb: Int = 0,
    /** CPU feature set the ggml dispatcher keys on; see [CpuVariant]. "unknown" when unreadable. */
    val cpuBackendVariant: String = CpuVariant.UNKNOWN,
    /** Out of scope for this build: no OpenCL probe exists, so this stays false rather than guessed. */
    val openClUsable: Boolean = false,
    /** `ActivityManager.isBackgroundRestricted()`, API 28+; false when the API is absent. */
    val backgroundRestricted: Boolean = false,
    /** `UsageStatsManager.getAppStandbyBucket()`, API 28+; [STANDBY_BUCKET_UNKNOWN] when unavailable. */
    val standbyBucket: Int = STANDBY_BUCKET_UNKNOWN,
    /**
     * Cores in the fastest frequency tier(s), from `cpufreq/cpuinfo_max_freq`: on a big.LITTLE phone
     * the cores that are not the low-power cluster. 0 when the kernel does not expose frequencies.
     */
    val performanceCores: Int = 0
) {
    /**
     * How much of this phone M0 is willing to occupy. The fractions are the only tuned constants in
     * the whole selection path; they live here alone so that changing them is visible in a diff.
     * They are a starting point to be replaced by device measurements, not a law.
     */
    val ceilingFraction: Double
        get() = when {
            isLowRamDevice || totalRamBytes < 4L * GIB -> 0.45
            totalRamBytes < 8L * GIB -> 0.55
            else -> 0.65
        }

    /**
     * `MemoryInfo.threshold` is the level at which Android starts killing background processes.
     * Staying two thresholds clear of it is what keeps M0 alive when the user opens a camera.
     */
    val systemReserveBytes: Long
        get() = maxOf(memoryThresholdBytes * 2, 256L * MIB)

    val usableBytes: Long
        get() = minOf(
            (availRamBytes - systemReserveBytes).coerceAtLeast(0L),
            (totalRamBytes * ceilingFraction).toLong()
        )

    val thermalPressure: Boolean
        get() = thermalStatus >= THERMAL_STATUS_MODERATE || (thermalHeadroom ?: 0f) >= 0.85f

    val powerPressure: Boolean
        get() = powerSaveMode || (batteryPercent in 1..14 && !charging)

    companion object {
        const val GIB = 1024L * 1024L * 1024L
        const val MIB = 1024L * 1024L

        /** `PowerManager.THERMAL_STATUS_MODERATE`, restated so this file needs no Android import. */
        const val THERMAL_STATUS_MODERATE = 2

        /** Standby bucket could not be read (API < 28, or the call was refused). Contributes nothing. */
        const val STANDBY_BUCKET_UNKNOWN = -1

        /** A profile that assumes nothing, for previews and for tests that only vary one field. */
        fun unknown(): DeviceProfile = DeviceProfile(
            fingerprint = "unknown",
            sdkInt = 26,
            abis = listOf("arm64-v8a"),
            socManufacturer = null,
            socModel = null,
            performanceClass = 0,
            cores = 4,
            totalRamBytes = 4L * GIB,
            availRamBytes = 1L * GIB,
            memoryThresholdBytes = 128L * MIB,
            memoryLow = false,
            isLowRamDevice = false,
            usableStorageBytes = 2L * GIB,
            thermalStatus = 0,
            thermalHeadroom = null,
            charging = false,
            batteryPercent = 50,
            powerSaveMode = false,
            lastExitWasResourceKill = false
        )
    }
}

/**
 * What one model would cost to run at a given shape. The three terms are the ones that actually
 * showed up in llama.cpp's own allocation log on 2026-09-04, so this is arithmetic, not a heuristic.
 */
data class MemoryCost(
    val weightsBytes: Long,
    val computeBufferBytes: Long,
    val kvCacheBytes: Long,
    val appOverheadBytes: Long
) {
    val totalBytes: Long
        get() = weightsBytes + computeBufferBytes + kvCacheBytes + appOverheadBytes
}

object MemoryCostCalculator {

    /**
     * llama.cpp reserves one logit row per micro-batch token. Verified against its own log on
     * 2026-09-04: at `n_ubatch = 512` with Gemma 3's 262,144-token vocabulary it reported
     * 518.75 MiB, and 512 × 262144 × 4 B is 512 MiB. At 128 it reported 129.69 MiB.
     */
    fun computeBufferBytes(microBatchTokens: Int, vocabSize: Int): Long =
        microBatchTokens.toLong() * vocabSize.toLong() * BYTES_PER_LOGIT + GRAPH_OVERHEAD_BYTES

    /**
     * Key and value, one entry per layer per token. Layer geometry comes from the GGUF at load time;
     * before the first load the caller supplies the conservative default in [KvGeometry.conservative].
     */
    fun kvCacheBytes(contextTokens: Int, geometry: KvGeometry): Long =
        2L * contextTokens * geometry.layers * geometry.kvHeads * geometry.headDim *
            geometry.bytesPerElement

    private const val BYTES_PER_LOGIT = 4L

    /** Graph tensors beside the logit buffer; llama.cpp reported ~6.75 MiB of these for Gemma 3 1B. */
    private const val GRAPH_OVERHEAD_BYTES = 8L * DeviceProfile.MIB
}

/**
 * The attention geometry that decides KV-cache size. Read from GGUF metadata after a model loads and
 * cached per model; [conservative] is what the very first budget uses, and it deliberately
 * over-estimates so a first run cannot be the one that gets killed.
 */
data class KvGeometry(
    val layers: Int,
    val kvHeads: Int,
    val headDim: Int,
    val bytesPerElement: Int = 2
) {
    companion object {
        fun conservative(): KvGeometry = KvGeometry(layers = 32, kvHeads = 8, headDim = 128)
    }
}
