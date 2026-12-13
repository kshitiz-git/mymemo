package app.m0.intelligence.device

/**
 * The part of a [DeviceProfile] that cannot change until the OS or the app is replaced. Everything
 * else on the profile (memory, thermal, battery, storage, standby bucket, last exit) is volatile and
 * is re-read on every profile build, never cached.
 */
data class StaticDeviceFacts(
    val fingerprint: String,
    val sdkInt: Int,
    val abis: List<String>,
    val socManufacturer: String?,
    val socModel: String?,
    val performanceClass: Int,
    val cores: Int,
    val totalRamBytes: Long,
    val isLowRamDevice: Boolean,
    val javaHeapLimitMb: Int,
    val cpuBackendVariant: String,
    val openClUsable: Boolean,
    val performanceCores: Int = 0
) {
    /** One `key=value` per line. Text rather than a binary format so a support dump can read it. */
    fun encode(): String = buildString {
        line("v", VERSION)
        line("fingerprint", fingerprint)
        line("sdkInt", sdkInt)
        line("abis", abis.joinToString(","))
        socManufacturer?.let { line("socManufacturer", it) }
        socModel?.let { line("socModel", it) }
        line("performanceClass", performanceClass)
        line("cores", cores)
        line("totalRamBytes", totalRamBytes)
        line("isLowRamDevice", isLowRamDevice)
        line("javaHeapLimitMb", javaHeapLimitMb)
        line("cpuBackendVariant", cpuBackendVariant)
        line("openClUsable", openClUsable)
        line("performanceCores", performanceCores)
    }

    companion object {
        /** 2 added performanceCores; a version-1 cache is discarded and the phone re-measured. */
        private const val VERSION = 2

        /** Null for anything incomplete or from another version: the caller then re-measures. */
        fun decode(text: String): StaticDeviceFacts? {
            val fields = text.lineSequence()
                .mapNotNull { row -> row.indexOf('=').takeIf { it > 0 }?.let { row.substring(0, it) to row.substring(it + 1) } }
                .toMap()
            if (fields["v"]?.toIntOrNull() != VERSION) return null
            return runCatching {
                StaticDeviceFacts(
                    fingerprint = fields.getValue("fingerprint"),
                    sdkInt = fields.getValue("sdkInt").toInt(),
                    abis = fields.getValue("abis").split(',').filter(String::isNotEmpty),
                    socManufacturer = fields["socManufacturer"],
                    socModel = fields["socModel"],
                    performanceClass = fields.getValue("performanceClass").toInt(),
                    cores = fields.getValue("cores").toInt(),
                    totalRamBytes = fields.getValue("totalRamBytes").toLong(),
                    isLowRamDevice = fields.getValue("isLowRamDevice").toBooleanStrict(),
                    javaHeapLimitMb = fields.getValue("javaHeapLimitMb").toInt(),
                    cpuBackendVariant = fields.getValue("cpuBackendVariant"),
                    openClUsable = fields.getValue("openClUsable").toBooleanStrict(),
                    performanceCores = fields.getValue("performanceCores").toInt()
                )
            }.getOrNull()
        }

        private fun StringBuilder.line(key: String, value: Any) {
            // A newline inside a value would forge a second field on decode.
            append(key).append('=').append(value.toString().replace('\n', ' ').replace('\r', ' ')).append('\n')
        }
    }
}

fun DeviceProfile.staticFacts() = StaticDeviceFacts(
    fingerprint = fingerprint,
    sdkInt = sdkInt,
    abis = abis,
    socManufacturer = socManufacturer,
    socModel = socModel,
    performanceClass = performanceClass,
    cores = cores,
    totalRamBytes = totalRamBytes,
    isLowRamDevice = isLowRamDevice,
    javaHeapLimitMb = javaHeapLimitMb,
    cpuBackendVariant = cpuBackendVariant,
    openClUsable = openClUsable,
    performanceCores = performanceCores
)

/**
 * One cached [StaticDeviceFacts] entry, valid only for the exact [cacheKey] it was saved under. The
 * key is the build fingerprint plus the app version, so an OS update or an app update that changes
 * what is measured (a new CPU-feature label, say) discards it and re-measures.
 *
 * Not keyed on the installed model set, although the spec lists it: every cached field is a fact
 * about the phone, none depends on which models are installed. The one field that would
 * (`openClUsable`, probed with the smallest catalogue model) is not probed in this build.
 */
class DeviceProfileCache(private val store: DeviceStateStore) {

    fun load(cacheKey: String): StaticDeviceFacts? {
        if (store.get(KEY_CACHE_KEY) != cacheKey) return null
        return store.get(KEY_FACTS)?.let(StaticDeviceFacts::decode)
    }

    fun save(cacheKey: String, facts: StaticDeviceFacts) {
        store.put(KEY_FACTS, facts.encode())
        store.put(KEY_CACHE_KEY, cacheKey)
    }

    private companion object {
        const val KEY_CACHE_KEY = "device_profile.cache_key"
        const val KEY_FACTS = "device_profile.facts"
    }
}
