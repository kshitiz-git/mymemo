package app.m0.intelligence.inference

/**
 * Switches an optional model off after [maxFailures] failed or out-of-time uses in a row, and back
 * on after [coolDownMs]. Without the cool-down one slow cold start (the first question after the
 * app opens loads the model from storage) kept the reranker off until the app was restarted.
 * Pure, so it is unit-tested with a fake clock.
 */
internal class FailureGate(
    private val maxFailures: Int,
    private val coolDownMs: Long,
    private val nowMs: () -> Long
) {
    private var failures = 0
    private var closedUntilMs = Long.MIN_VALUE

    @Synchronized
    fun isOpen(): Boolean = nowMs() >= closedUntilMs

    @Synchronized
    fun record(success: Boolean) {
        if (success) {
            failures = 0
            return
        }
        failures++
        if (failures >= maxFailures) {
            failures = 0
            closedUntilMs = nowMs() + coolDownMs
        }
    }
}
