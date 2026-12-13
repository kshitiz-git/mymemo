package app.m0.intelligence

import app.m0.intelligence.inference.FailureGate
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailureGateTest {

    @Test
    fun closesAfterTheFailureLimitAndReopensAfterTheCoolDown() {
        var now = 0L
        val gate = FailureGate(maxFailures = 2, coolDownMs = 600_000L, nowMs = { now })
        assertTrue(gate.isOpen())
        gate.record(success = false)
        assertTrue(gate.isOpen())
        gate.record(success = false)
        assertFalse(gate.isOpen())
        now += 599_999L
        assertFalse(gate.isOpen())
        now += 1L
        assertTrue(gate.isOpen())
    }

    @Test
    fun aSuccessResetsTheCount() {
        var now = 0L
        val gate = FailureGate(maxFailures = 2, coolDownMs = 600_000L, nowMs = { now })
        gate.record(success = false)
        gate.record(success = true)
        gate.record(success = false)
        assertTrue(gate.isOpen())
    }
}
