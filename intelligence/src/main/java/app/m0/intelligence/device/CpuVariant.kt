package app.m0.intelligence.device

/**
 * Names the CPU feature set ggml's runtime dispatch (`GGML_CPU_ALL_VARIANTS`) chooses between, read
 * from `/proc/cpuinfo`.
 *
 * This is NOT the name of the `libggml-cpu-*.so` that was actually loaded. Only the native layer
 * knows that, and `llama-runtime` exposes no accessor for it yet. When one exists, replace this.
 * Until then the field reports the inputs of the dispatcher's decision, which is what a support
 * question needs ("does this phone have dot-product and i8mm?"), labelled for what it is.
 */
internal object CpuVariant {
    const val UNKNOWN = "unknown"

    /** Linux hwcap names for the extensions that separate ggml's Arm variants. */
    private val ARM_FEATURES = listOf("asimddp", "asimdhp", "i8mm", "bf16", "sve", "sve2", "sme")
    private val X86_FEATURES = listOf("avx2", "avx512f", "avx512_vnni", "avx_vnni", "amx_tile")

    /**
     * A feature counts only if every core reports it: big.LITTLE parts can differ, and code that
     * assumes an extension runs on whichever core the scheduler picks.
     */
    fun fromCpuInfo(cpuInfo: String): String {
        val armLines = featureLines(cpuInfo, "Features")
        if (armLines.isNotEmpty()) return label("arm64", ARM_FEATURES, armLines)
        val x86Lines = featureLines(cpuInfo, "flags")
        if (x86Lines.isNotEmpty()) return label("x86_64", X86_FEATURES, x86Lines)
        return UNKNOWN
    }

    private fun featureLines(cpuInfo: String, key: String): List<Set<String>> =
        cpuInfo.lineSequence()
            .filter { it.trimStart().startsWith(key) && it.contains(':') }
            .map { line -> line.substringAfter(':').trim().split(Regex("\\s+")).toSet() }
            .toList()

    private fun label(prefix: String, known: List<String>, perCore: List<Set<String>>): String {
        val shared = known.filter { feature -> perCore.all { feature in it } }
        return if (shared.isEmpty()) "$prefix:baseline" else "$prefix:" + shared.joinToString("+")
    }
}
