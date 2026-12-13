package app.m0.intelligence

import app.m0.intelligence.device.CpuTopology
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CpuTopologyTest {

    @Test
    fun `a big-little phone counts only the cores above the low-power cluster`() {
        // OnePlus Nord CE4 (Snapdragon 7 Gen 3, ro.soc.model SM7550), read from cpuinfo_max_freq on 2026-11-10.
        val nordCe4 = listOf(1_804_800L, 1_804_800, 1_804_800, 1_804_800, 2_400_000, 2_400_000, 2_400_000, 2_630_400)
        assertEquals(4, CpuTopology.performanceCores(nordCe4))
    }

    @Test
    fun `one shared frequency means every core counts`() {
        assertEquals(4, CpuTopology.performanceCores(listOf(2_000_000L, 2_000_000, 2_000_000, 2_000_000)))
    }

    @Test
    fun `nothing readable gives zero so the caller falls back`() {
        assertEquals(0, CpuTopology.performanceCores(emptyList()))
        assertEquals(0, CpuTopology.performanceCores(listOf(0L, -1L)))
    }
}
