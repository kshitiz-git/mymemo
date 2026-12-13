package app.m0.intelligence.device

/** Pure reading of the CPU layout, kept apart from sysfs so it can be unit-tested. */
object CpuTopology {

    /**
     * Cores whose maximum frequency is above the slowest cluster's: the performance cores of a
     * big.LITTLE phone. Every core when all share one frequency (no low-power cluster to avoid).
     * 0 when nothing was readable, so the caller falls back to the plain core count.
     */
    fun performanceCores(maxFrequenciesKhz: List<Long>): Int {
        val known = maxFrequenciesKhz.filter { it > 0 }
        if (known.isEmpty()) return 0
        val slowest = known.min()
        val fast = known.count { it > slowest }
        return if (fast == 0) known.size else fast
    }
}
