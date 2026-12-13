package app.m0.intelligence

import app.m0.intelligence.device.MemoryCost
import app.m0.intelligence.lifecycle.ModelLifecycle
import app.m0.intelligence.lifecycle.ModelResidency
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModelLifecycleTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun stop() = scope.cancel()

    private suspend fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for $what")
            delay(5)
        }
    }

    @Test
    fun `an unused model is released after the idle period`() = runBlocking {
        val releases = AtomicInteger()
        val lifecycle = ModelLifecycle(scope, idleMs = 60) { releases.incrementAndGet() }
        lifecycle.markUsed()
        waitUntil("release") { releases.get() == 1 }
        delay(150)
        assertEquals(1, releases.get(), "released once, not repeatedly, while nothing uses it")
    }

    @Test
    fun `use keeps pushing the release back`() = runBlocking {
        val releases = AtomicInteger()
        val lifecycle = ModelLifecycle(scope, idleMs = 200) { releases.incrementAndGet() }
        val start = System.nanoTime()
        repeat(6) {
            lifecycle.markUsed()
            delay(50)
            assertEquals(0, releases.get(), "still in use after ${(System.nanoTime() - start) / 1_000_000} ms")
        }
        waitUntil("release after the last use") { releases.get() == 1 }
    }

    @Test
    fun `a model used again after a release is watched and released again`() = runBlocking {
        val releases = AtomicInteger()
        val lifecycle = ModelLifecycle(scope, idleMs = 50) { releases.incrementAndGet() }
        lifecycle.markUsed()
        waitUntil("first release") { releases.get() == 1 }
        lifecycle.markUsed()
        waitUntil("second release") { releases.get() == 2 }
    }

    @Test
    fun `isIdle is false right after use and true once the period has passed`() = runBlocking {
        val lifecycle = ModelLifecycle(scope, idleMs = 80) { }
        lifecycle.markUsed()
        assertFalse(lifecycle.isIdle())
        delay(120)
        assertTrue(lifecycle.isIdle())
    }

    @Test
    fun `a use that lands while the release is running is not followed by an unload`() = runBlocking {
        // The owner's release re-checks isIdle() under its lock. Model that: the first release call
        // sees a fresh use (the answer began while it waited), so it does nothing.
        val unloads = AtomicInteger()
        lateinit var lifecycle: ModelLifecycle
        val calls = AtomicInteger()
        lifecycle = ModelLifecycle(scope, idleMs = 60) {
            if (calls.incrementAndGet() == 1) lifecycle.markUsed()
            if (lifecycle.isIdle()) unloads.incrementAndGet()
        }
        lifecycle.markUsed()
        waitUntil("second release attempt") { calls.get() >= 2 }
        waitUntil("real unload") { unloads.get() == 1 }
        assertEquals(1, unloads.get())
    }

    @Test
    fun `a failing release is reported once and does not spin or kill the scope`() = runBlocking {
        val errors = AtomicInteger()
        val calls = AtomicInteger()
        val lifecycle = ModelLifecycle(scope, idleMs = 40, onError = { errors.incrementAndGet() }) {
            calls.incrementAndGet()
            error("engine closed")
        }
        lifecycle.markUsed()
        waitUntil("error reported") { errors.get() == 1 }
        delay(150)
        assertEquals(1, calls.get())
        assertEquals(1, errors.get())
        // The scope is still alive: a later use schedules a fresh watcher.
        lifecycle.markUsed()
        waitUntil("second attempt") { calls.get() == 2 }
    }

    // ---- ModelResidency ---------------------------------------------------------------------

    private fun cost(total: Long) = MemoryCost(
        weightsBytes = total / 2,
        computeBufferBytes = total / 4,
        kvCacheBytes = total / 8,
        appOverheadBytes = total - total / 2 - total / 4 - total / 8
    )

    @Test
    fun `both models stay resident only when a known budget holds them together`() {
        val gib = 1024L * 1024L * 1024L
        assertTrue(ModelResidency.bothFit(budgetBytes = 2 * gib, generator = cost(gib), embedderBytes = gib / 2))
        assertTrue(
            ModelResidency.bothFit(budgetBytes = gib + gib / 2, generator = cost(gib), embedderBytes = gib / 2),
            "exactly the budget fits"
        )
        assertFalse(ModelResidency.bothFit(budgetBytes = gib + gib / 2 - 1, generator = cost(gib), embedderBytes = gib / 2))
    }

    @Test
    fun `an unknown budget or an unmeasured answer model never relaxes the rule`() {
        val gib = 1024L * 1024L * 1024L
        assertFalse(ModelResidency.bothFit(budgetBytes = null, generator = cost(gib), embedderBytes = 1))
        assertFalse(ModelResidency.bothFit(budgetBytes = 64 * gib, generator = null, embedderBytes = 1))
    }
}
