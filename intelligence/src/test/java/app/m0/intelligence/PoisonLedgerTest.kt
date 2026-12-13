package app.m0.intelligence

import app.m0.intelligence.device.ExitKind
import app.m0.intelligence.device.ExitRecord
import app.m0.intelligence.device.PoisonLedger
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import app.m0.intelligence.device.Selection
import app.m0.intelligence.device.SelectionGate
import app.m0.intelligence.device.ShapeKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PoisonLedgerTest {

    private val fp = "google/pixel/test:15/build:user/release-keys"
    private val shape = ShapeKey("gemma:806058240", 2048, 128)

    private fun lowMemory(at: Long, cached: Boolean = false) = ExitRecord(at, ExitKind.LOW_MEMORY, cached)
    private fun sigkill(at: Long) = ExitRecord(at, ExitKind.SIGKILL, wasCached = false)
    private fun other(at: Long) = ExitRecord(at, ExitKind.OTHER, wasCached = false)

    /** A fresh ledger over the same store: what the next process sees after a kill. */
    private fun relaunch(store: MapStateStore) = PoisonLedger(store)

    @Test
    fun `a low-memory kill of a working process poisons the shape it was running`() {
        val store = MapStateStore()
        PoisonLedger(store).recordLive(fp, shape)

        val next = relaunch(store)
        assertEquals(shape, next.reconcile(fp, lowMemory(1_000)))
        assertEquals(setOf(shape), next.poisoned(fp))
        // And it survives yet another process: persisted, not held in memory.
        assertEquals(setOf(shape), relaunch(store).poisoned(fp))
    }

    @Test
    fun `a cached process reclaimed for memory is housekeeping, not a verdict`() {
        val store = MapStateStore()
        PoisonLedger(store).recordLive(fp, shape)
        assertNull(relaunch(store).reconcile(fp, lowMemory(1_000, cached = true)))
        assertTrue(relaunch(store).poisoned(fp).isEmpty())
    }

    @Test
    fun `a cached process reclaimed during a generation still counts`() {
        val store = MapStateStore()
        PoisonLedger(store).apply { recordLive(fp, shape); markGeneration(true) }
        assertEquals(shape, relaunch(store).reconcile(fp, lowMemory(1_000, cached = true)))
    }

    @Test
    fun `sigkill poisons only when a generation was in flight`() {
        val idle = MapStateStore()
        PoisonLedger(idle).recordLive(fp, shape)
        assertNull(relaunch(idle).reconcile(fp, sigkill(1_000)), "a swipe-away is not a verdict")

        val busy = MapStateStore()
        PoisonLedger(busy).apply { recordLive(fp, shape); markGeneration(true) }
        assertEquals(shape, relaunch(busy).reconcile(fp, sigkill(1_000)))
    }

    @Test
    fun `a clean generation leaves no marker behind to blame the next kill on`() {
        val store = MapStateStore()
        PoisonLedger(store).apply {
            recordLive(fp, shape)
            markGeneration(true)
            markGeneration(false)
        }
        assertNull(relaunch(store).reconcile(fp, sigkill(1_000)))
    }

    @Test
    fun `an ordinary exit never poisons, and consumes the generation marker`() {
        val store = MapStateStore()
        PoisonLedger(store).apply { recordLive(fp, shape); markGeneration(true) }
        assertNull(relaunch(store).reconcile(fp, other(1_000)))
        // The stale marker must not turn a later, unrelated SIGKILL into a verdict.
        assertNull(relaunch(store).reconcile(fp, sigkill(2_000)))
    }

    @Test
    fun `one death is judged once however many times the profile is rebuilt`() {
        val store = MapStateStore()
        PoisonLedger(store).recordLive(fp, shape)
        val ledger = relaunch(store)
        val record = lowMemory(1_000)
        assertNotNull(ledger.reconcile(fp, record))
        assertNull(ledger.reconcile(fp, record))

        // So a user who cleared the poison is not re-poisoned by the same old record.
        ledger.clear(fp)
        assertNull(ledger.reconcile(fp, record))
        assertTrue(ledger.poisoned(fp).isEmpty())
    }

    @Test
    fun `poison is per fingerprint, so an OS update starts clean`() {
        val store = MapStateStore()
        PoisonLedger(store).recordLive(fp, shape)
        relaunch(store).reconcile(fp, lowMemory(1_000))
        assertTrue(relaunch(store).poisoned("google/pixel/test:16/newer:user/release-keys").isEmpty())
    }

    @Test
    fun `a kill with no live shape recorded poisons nothing`() {
        val store = MapStateStore()
        assertNull(relaunch(store).reconcile(fp, lowMemory(1_000)))
        PoisonLedger(store).recordLive(fp, shape)
        PoisonLedger(store).recordLive(fp, null)
        assertNull(relaunch(store).reconcile(fp, lowMemory(2_000)), "retrieval-only runs no model")
    }

    @Test
    fun `no exit record means nothing to judge`() {
        assertNull(PoisonLedger(MapStateStore()).reconcile(fp, null))
    }

    @Test
    fun `clear lifts every poisoned shape`() {
        val ledger = PoisonLedger(MapStateStore())
        ledger.poison(fp, shape)
        ledger.poison(fp, ShapeKey("other", 512, 32))
        assertEquals(2, ledger.poisoned(fp).size)
        ledger.clear(fp)
        assertTrue(ledger.poisoned(fp).isEmpty())
    }

    @Test
    fun `a shape key survives a model id that contains the separator`() {
        val awkward = ShapeKey("my|model|file.gguf:123", 1024, 64)
        assertEquals(awkward, ShapeKey.decode(awkward.encode()))
        assertNull(ShapeKey.decode("garbage"))
        assertNull(ShapeKey.decode("id|notanumber|64"))
    }

    /**
     * The acceptance test for "a poisoned config is never re-selected automatically": repeated
     * low-memory kills, one process per loop turn, over a persisted ledger, driving the real
     * selection function exactly as AdaptiveRuntime does (reconcile, select with the poisoned set,
     * record the live shape).
     */
    @Test
    fun `across repeated kills no poisoned shape is ever selected again until the user clears it`() {
        val store = MapStateStore()
        val profile = phone(8.0, 4.0, fingerprint = fp)
        val model = gemmaModel()
        val everChosen = mutableListOf<RuntimeConfig>()
        var clock = 0L

        var exhausted = false
        repeat(80) {
            if (exhausted) return@repeat
            val ledger = PoisonLedger(store) // a new process
            if (everChosen.isNotEmpty()) ledger.reconcile(fp, lowMemory(++clock))
            val poisoned = ledger.poisoned(fp)

            val selection = RuntimePolicyEngine.select(
                profile, model, GEMMA3_VOCAB, poisoned = poisoned
            )
            when (selection) {
                is Selection.Run -> {
                    assertFalse(
                        selection.config.shapeKey in poisoned,
                        "re-selected poisoned ${selection.config.shapeKey}; poisoned=$poisoned"
                    )
                    assertTrue(
                        costBytes(selection.config.shapeKey) < (poisoned.minOfOrNull { costBytes(it) } ?: Long.MAX_VALUE),
                        "${selection.config.shapeKey} needs at least as much memory as a poisoned shape"
                    )
                    everChosen += selection.config
                    ledger.recordLive(fp, selection.config.shapeKey)
                }
                is Selection.RetrievalOnly -> {
                    assertEquals(SelectionGate.POISONED, selection.gate)
                    ledger.recordLive(fp, null)
                    exhausted = true
                }
            }
        }
        assertTrue(exhausted, "the ladder is finite, so repeated kills must end in retrieval-only")
        assertTrue(everChosen.size > 5, "each kill should have stepped down, got ${everChosen.size} shapes")
        assertEquals(everChosen.size, everChosen.map { it.shapeKey }.toSet().size, "a shape repeated")
        // Strictly shrinking in memory at every step: never sideways, never back up.
        everChosen.zipWithNext().forEach { (a, b) ->
            assertTrue(
                costBytes(b.shapeKey) < costBytes(a.shapeKey),
                "${b.shapeKey} does not need less memory than ${a.shapeKey}"
            )
        }

        // The explicit user action brings the full shape back.
        PoisonLedger(store).clear(fp)
        val afterClear = RuntimePolicyEngine.select(
            profile, model, GEMMA3_VOCAB, poisoned = PoisonLedger(store).poisoned(fp)
        ) as Selection.Run
        assertEquals(everChosen.first().shapeKey, afterClear.config.shapeKey)
    }
}
