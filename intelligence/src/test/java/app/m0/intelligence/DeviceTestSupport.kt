package app.m0.intelligence

import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.DeviceStateStore
import app.m0.intelligence.device.KvGeometry
import app.m0.intelligence.device.MemoryCostCalculator
import app.m0.intelligence.device.ModelRequirements
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import app.m0.intelligence.device.Selection
import app.m0.intelligence.device.ShapeKey

/** A [DeviceStateStore] over a map. Two instances over one map model two process lifetimes. */
class MapStateStore(val map: MutableMap<String, String> = mutableMapOf()) : DeviceStateStore {
    override fun get(key: String): String? = map[key]

    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

internal const val GEMMA3_1B_WEIGHTS = 806_058_240L
internal const val GEMMA3_VOCAB = 262_144

internal fun gemmaModel(
    modelId: String = "gemma-3-1b-it",
    bytes: Long = GEMMA3_1B_WEIGHTS,
    abis: Set<String> = setOf("arm64-v8a", "x86_64"),
    minSdk: Int = 26
) = ModelRequirements(modelId, bytes, abis, minSdk)

/** A fabricated phone. Only the fields a selection rule reads are parameters. */
internal fun phone(
    totalGb: Double,
    availableGb: Double,
    cores: Int = 8,
    thermal: Int = 0,
    powerSave: Boolean = false,
    battery: Int = 80,
    lowRam: Boolean = false,
    storageBytes: Long = 8L * DeviceProfile.GIB,
    abis: List<String> = listOf("arm64-v8a"),
    sdkInt: Int = 34,
    fingerprint: String = "test/fingerprint:1"
) = DeviceProfile.unknown().copy(
    fingerprint = fingerprint,
    sdkInt = sdkInt,
    abis = abis,
    cores = cores,
    totalRamBytes = (totalGb * DeviceProfile.GIB).toLong(),
    availRamBytes = (availableGb * DeviceProfile.GIB).toLong(),
    memoryThresholdBytes = 128L * DeviceProfile.MIB,
    isLowRamDevice = lowRam,
    usableStorageBytes = storageBytes,
    thermalStatus = thermal,
    powerSaveMode = powerSave,
    batteryPercent = battery
)

/** The config of a [Selection.Run]; fails the test with the refusal reason otherwise. */
internal fun Selection.runConfig(): RuntimeConfig = when (this) {
    is Selection.Run -> config
    is Selection.RetrievalOnly -> error("expected a model to run, got retrieval-only: $gate / $reason")
}

internal fun selectConfig(
    profile: DeviceProfile,
    model: ModelRequirements = gemmaModel(),
    benchmarkedThreads: Int? = null,
    poisoned: Set<ShapeKey> = emptySet()
): RuntimeConfig = RuntimePolicyEngine.select(
    profile = profile,
    model = model,
    vocabSize = GEMMA3_VOCAB,
    benchmarkedThreads = benchmarkedThreads,
    poisoned = poisoned
).runConfig()

/** What a shape costs under the same assumptions the policy engine's first selection uses. */
internal fun costBytes(shape: ShapeKey, weights: Long = GEMMA3_1B_WEIGHTS): Long =
    weights +
        MemoryCostCalculator.computeBufferBytes(shape.microBatchTokens, GEMMA3_VOCAB) +
        MemoryCostCalculator.kvCacheBytes(shape.contextTokens, KvGeometry.conservative()) +
        RuntimePolicyEngine.DEFAULT_APP_OVERHEAD_BYTES
