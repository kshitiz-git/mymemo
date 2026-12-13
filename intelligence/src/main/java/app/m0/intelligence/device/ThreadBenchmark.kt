package app.m0.intelligence.device

import kotlinx.coroutines.withTimeoutOrNull

/**
 * One fixed generation workload run at a given thread count. Implemented by whoever owns the
 * generator, because only it can load a model: load the smallest model at context 512 and
 * micro-batch 64, prefill a fixed prompt, decode a fixed 32 tokens with `n_threads = threads`, and
 * return decoded tokens per second. Return null if the run failed. It must be cancellable: the
 * benchmark cancels it when the time budget runs out.
 */
fun interface ThreadProbe {
    suspend fun decodeTokensPerSecond(threads: Int): Double?
}

data class ThreadBenchmarkResult(
    val fingerprint: String,
    val bestThreads: Int,
    val bestDecodeTokensPerSecond: Double,
    /** Every thread count that finished inside the budget, with its decode tokens/s. */
    val samples: Map<Int, Double>,
    val measuredAtMs: Long
) {
    fun encode(): String = buildString {
        append(fingerprint.replace('\n', ' ')).append('\n')
        append(bestThreads).append('\n')
        append(bestDecodeTokensPerSecond).append('\n')
        append(samples.entries.joinToString(",") { "${it.key}:${it.value}" }).append('\n')
        append(measuredAtMs)
    }

    companion object {
        fun decode(text: String): ThreadBenchmarkResult? = runCatching {
            val rows = text.split('\n')
            ThreadBenchmarkResult(
                fingerprint = rows[0],
                bestThreads = rows[1].toInt(),
                bestDecodeTokensPerSecond = rows[2].toDouble(),
                samples = rows[3].split(',').filter(String::isNotEmpty).associate {
                    it.substringBefore(':').toInt() to it.substringAfter(':').toDouble()
                },
                measuredAtMs = rows[4].toLong()
            )
        }.getOrNull()
    }
}

/** One result per build fingerprint: "benchmarked once", and never again until the OS changes. */
class ThreadBenchmarkStore(private val store: DeviceStateStore) {

    fun load(fingerprint: String): ThreadBenchmarkResult? =
        store.get(key(fingerprint))?.let(ThreadBenchmarkResult::decode)
            ?.takeIf { it.fingerprint == fingerprint }

    fun save(result: ThreadBenchmarkResult) = store.put(key(result.fingerprint), result.encode())

    private fun key(fingerprint: String) = "benchmark.threads.$fingerprint"
}

/**
 * Finds the thread count that decodes fastest on this phone, replacing the unmeasured
 * `clamp(cores - 1, 2, 6)` guess. Bounded twice over: at most three candidate counts, and a hard
 * wall-clock budget after which the best result so far is returned.
 */
object ThreadBenchmark {

    /** Spec section 8: a hard 45 s budget for the whole first-run benchmark. */
    const val BUDGET_MS = 45_000L

    /**
     * 2, 4 and cores - 1, as the spec says, clamped to what the policy allows and to the cores that
     * exist, ascending so the cheapest run goes first and a timeout still leaves a usable answer.
     */
    fun candidates(cores: Int): List<Int> =
        listOf(2, 4, cores - 1)
            .map { it.coerceIn(RuntimePolicyEngine.MIN_THREADS, RuntimePolicyEngine.MAX_THREADS) }
            .filter { it <= cores }
            .distinct()
            .sorted()

    /**
     * @return the best result over the candidates that finished, or null when none did. On a tie the
     *   smaller thread count wins: the same speed for less battery.
     */
    suspend fun run(
        fingerprint: String,
        cores: Int,
        probe: ThreadProbe,
        nowMs: () -> Long = System::currentTimeMillis,
        budgetMs: Long = BUDGET_MS
    ): ThreadBenchmarkResult? {
        val startedMs = nowMs()
        val samples = linkedMapOf<Int, Double>()
        for (threads in candidates(cores)) {
            val remainingMs = budgetMs - (nowMs() - startedMs)
            if (remainingMs <= 0) break
            val tokensPerSecond = withTimeoutOrNull(remainingMs) { probe.decodeTokensPerSecond(threads) }
            if (tokensPerSecond != null && tokensPerSecond.isFinite() && tokensPerSecond > 0.0) {
                samples[threads] = tokensPerSecond
            }
        }
        val best = samples.entries.fold(null as Map.Entry<Int, Double>?) { top, entry ->
            if (top == null || entry.value > top.value) entry else top
        } ?: return null
        return ThreadBenchmarkResult(fingerprint, best.key, best.value, samples, nowMs())
    }
}
