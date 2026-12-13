package app.m0.intelligence

import app.m0.intelligence.device.ThreadBenchmark
import app.m0.intelligence.device.ThreadBenchmarkResult
import app.m0.intelligence.device.ThreadBenchmarkStore
import app.m0.intelligence.device.ThreadProbe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadBenchmarkTest {

    private val fp = "google/pixel/test:15/build:user/release-keys"

    @Test
    fun `candidates are 2, 4 and cores minus one, clamped and distinct`() {
        assertEquals(listOf(2, 4, 6), ThreadBenchmark.candidates(8))
        assertEquals(listOf(2, 4, 6), ThreadBenchmark.candidates(12)) // capped at the policy maximum
        assertEquals(listOf(2, 3, 4), ThreadBenchmark.candidates(4))
        assertEquals(listOf(2), ThreadBenchmark.candidates(2))
        assertEquals(emptyList<Int>(), ThreadBenchmark.candidates(1))
    }

    @Test
    fun `the fastest thread count wins, which need not be the most threads`() = runBlocking {
        val tps = mapOf(2 to 6.0, 4 to 9.5, 6 to 8.1) // more threads slower: big.LITTLE contention
        val result = ThreadBenchmark.run(fp, 8, { threads -> tps[threads] })!!
        assertEquals(4, result.bestThreads)
        assertEquals(9.5, result.bestDecodeTokensPerSecond)
        assertEquals(tps, result.samples)
    }

    @Test
    fun `a tie goes to the smaller thread count, same speed for less battery`() = runBlocking {
        val result = ThreadBenchmark.run(fp, 8, { 7.0 })!!
        assertEquals(2, result.bestThreads)
    }

    @Test
    fun `a failed run is skipped, and no successful run at all is null`() = runBlocking {
        val partial = ThreadBenchmark.run(fp, 8, { threads -> if (threads == 4) null else 5.0 })!!
        assertEquals(setOf(2, 6), partial.samples.keys)

        assertNull(ThreadBenchmark.run(fp, 8, { null }))
        assertNull(ThreadBenchmark.run(fp, 8, { Double.NaN }))
        assertNull(ThreadBenchmark.run(fp, 8, { 0.0 }))
        assertNull(ThreadBenchmark.run(fp, 1, { 5.0 }), "a one-core phone has nothing to choose between")
    }

    @Test
    fun `the budget stops new runs and keeps what already finished`() = runBlocking {
        var now = 0L
        val ran = mutableListOf<Int>()
        val probe = ThreadProbe { threads ->
            ran += threads
            now += 25_000 // each run "takes" 25 s on the fake clock
            threads.toDouble()
        }
        val result = ThreadBenchmark.run(fp, 8, probe, nowMs = { now }, budgetMs = 45_000)!!
        assertEquals(listOf(2, 4), ran, "after 50 s of a 45 s budget the third run must not start")
        assertEquals(4, result.bestThreads)
    }

    @Test
    fun `a probe that hangs is cancelled when the budget runs out`() = runBlocking {
        val hung = ThreadProbe { delay(60_000); 1.0 }
        val started = System.nanoTime()
        val result = ThreadBenchmark.run(fp, 4, hung, budgetMs = 40)
        assertNull(result)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(tookMs < 5_000, "benchmark waited $tookMs ms on a hung probe")
    }

    @Test
    fun `a result is stored per fingerprint and read back unchanged`() {
        val store = ThreadBenchmarkStore(MapStateStore())
        assertNull(store.load(fp))
        val result = ThreadBenchmarkResult(fp, 4, 9.5, mapOf(2 to 6.0, 4 to 9.5), 1_700_000_000_000)
        store.save(result)
        assertEquals(result, store.load(fp))
        assertNull(store.load("another/build"), "a different build must re-benchmark")
    }

    @Test
    fun `a corrupt stored result is treated as absent, not as a crash`() {
        val backing = MapStateStore()
        backing.put("benchmark.threads.$fp", "not a result")
        assertNull(ThreadBenchmarkStore(backing).load(fp))
        assertNotNull(ThreadBenchmarkResult.decode(ThreadBenchmarkResult(fp, 2, 1.0, mapOf(2 to 1.0), 5).encode()))
    }
}
