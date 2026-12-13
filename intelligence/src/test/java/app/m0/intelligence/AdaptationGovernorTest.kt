package app.m0.intelligence

import app.m0.intelligence.device.AdaptationGovernor
import app.m0.intelligence.device.AdaptationGovernor.Action
import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.Pressure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AdaptationGovernorTest {

    private val comfortable = Pressure.NONE
    private val watch = Pressure(1, "battery saver")
    private val bad = Pressure(2, "warm")
    private val emergency = Pressure(3, "critical")
    private val second = 1_000L
    private val minute = 60 * second

    @Test
    fun `one bad sample does not reduce, two in a row do`() {
        val governor = AdaptationGovernor()
        assertEquals(Action.NONE, governor.onSample(0, bad, canUpgrade = false))
        assertEquals(Action.REDUCE, governor.onSample(5 * second, bad, canUpgrade = false))
    }

    @Test
    fun `a good sample between two bad ones resets the streak`() {
        val governor = AdaptationGovernor()
        assertEquals(Action.NONE, governor.onSample(0, bad, false))
        assertEquals(Action.NONE, governor.onSample(5 * second, comfortable, false))
        assertEquals(Action.NONE, governor.onSample(10 * second, bad, false))
        assertEquals(Action.REDUCE, governor.onSample(15 * second, bad, false))
    }

    @Test
    fun `a watch sample neither counts as bad nor as quiet`() {
        val governor = AdaptationGovernor()
        assertEquals(Action.NONE, governor.onSample(0, bad, false))
        assertEquals(Action.NONE, governor.onSample(5 * second, watch, false))
        assertEquals(Action.NONE, governor.onSample(10 * second, bad, false))
    }

    @Test
    fun `an emergency reduces at once`() {
        assertEquals(Action.REDUCE, AdaptationGovernor().onSample(0, emergency, false))
    }

    @Test
    fun `reductions are rate limited so a sustained hot spell cannot reload the model every few seconds`() {
        val governor = AdaptationGovernor()
        governor.onSample(0, bad, false)
        assertEquals(Action.REDUCE, governor.onSample(5 * second, bad, false))
        // Still hot, still bad, but inside the 60 s cooldown.
        assertEquals(Action.NONE, governor.onSample(10 * second, bad, false))
        assertEquals(Action.NONE, governor.onSample(15 * second, bad, false))
        assertEquals(Action.NONE, governor.onSample(60 * second, emergency, false))
        // Past the cooldown the next pair is allowed to act again.
        assertEquals(Action.REDUCE, governor.onSample(66 * second, emergency, false))
    }

    @Test
    fun `an upgrade needs ten unbroken quiet minutes and then only one step`() {
        val governor = AdaptationGovernor()
        governor.onSample(0, bad, true)
        assertEquals(Action.REDUCE, governor.onSample(5 * second, bad, true))

        // The quiet clock starts at the first comfortable sample, 30 s after the reduction.
        val quietStart = 35 * second
        assertEquals(Action.NONE, governor.onSample(quietStart, comfortable, true))
        assertEquals(Action.NONE, governor.onSample(quietStart + 9 * minute, comfortable, true))
        assertEquals(Action.NONE, governor.onSample(quietStart + 10 * minute - 1, comfortable, true))
        assertEquals(Action.UPGRADE, governor.onSample(quietStart + 10 * minute, comfortable, true))

        // One step per ten minutes: the very next samples do not climb again.
        assertEquals(Action.NONE, governor.onSample(quietStart + 10 * minute + 30 * second, comfortable, true))
        assertEquals(Action.NONE, governor.onSample(quietStart + 19 * minute, comfortable, true))
        assertEquals(Action.UPGRADE, governor.onSample(quietStart + 20 * minute, comfortable, true))
    }

    @Test
    fun `a single watch sample in the quiet period restarts the ten minutes`() {
        val governor = AdaptationGovernor()
        governor.onSample(0, comfortable, true)
        governor.onSample(9 * minute, watch, true)
        assertEquals(Action.NONE, governor.onSample(9 * minute + 30 * second, comfortable, true))
        assertEquals(Action.NONE, governor.onSample(19 * minute, comfortable, true))
        assertEquals(Action.UPGRADE, governor.onSample(9 * minute + 30 * second + 10 * minute, comfortable, true))
    }

    @Test
    fun `nothing to upgrade to means no upgrade, however quiet`() {
        val governor = AdaptationGovernor()
        governor.onSample(0, comfortable, false)
        assertEquals(Action.NONE, governor.onSample(60 * minute, comfortable, false))
    }

    @Test
    fun `a fresh selection restarts the clocks`() {
        val governor = AdaptationGovernor()
        governor.onSample(0, comfortable, true)
        governor.reset(9 * minute)
        assertEquals(Action.NONE, governor.onSample(10 * minute, comfortable, true))
        assertEquals(Action.UPGRADE, governor.onSample(19 * minute, comfortable, true))
    }

    // ---- what counts as pressure ----

    @Test
    fun `low memory and a warm phone are bad, battery saver is only worth watching`() {
        val base = DeviceProfile.unknown()
        assertEquals(0, Pressure.of(base).score)
        assertEquals(2, Pressure.of(base.copy(memoryLow = true)).score)
        assertEquals(2, Pressure.of(base.copy(thermalStatus = DeviceProfile.THERMAL_STATUS_MODERATE)).score)
        assertEquals(2, Pressure.of(base.copy(thermalHeadroom = 0.9f)).score)
        assertEquals(1, Pressure.of(base.copy(powerSaveMode = true)).score)
    }

    @Test
    fun `a missing thermal reading contributes nothing instead of degrading the phone`() {
        val noHal = DeviceProfile.unknown().copy(thermalStatus = 0, thermalHeadroom = null)
        assertEquals(0, Pressure.of(noHal).score)
        val unknownBucket = DeviceProfile.unknown().copy(standbyBucket = DeviceProfile.STANDBY_BUCKET_UNKNOWN)
        assertEquals(0, Pressure.of(unknownBucket).score)
    }

    @Test
    fun `only the two running trim levels are pressure, leaving the screen is not`() {
        assertEquals(3, Pressure.fromTrimLevel(15).score) // TRIM_MEMORY_RUNNING_CRITICAL
        assertEquals(2, Pressure.fromTrimLevel(10).score) // TRIM_MEMORY_RUNNING_LOW
        assertEquals(0, Pressure.fromTrimLevel(5).score)  // TRIM_MEMORY_RUNNING_MODERATE
        // UI_HIDDEN, BACKGROUND, MODERATE, COMPLETE: the old `level >= 15` check reduced the model
        // every time the user switched apps.
        listOf(20, 40, 60, 80).forEach { assertEquals(0, Pressure.fromTrimLevel(it).score, "level $it") }
    }
}
