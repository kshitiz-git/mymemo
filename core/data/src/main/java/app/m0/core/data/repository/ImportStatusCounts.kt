package app.m0.core.data.repository

import app.m0.core.domain.model.FailedFileItem
import app.m0.core.domain.model.ImportStatusState

/**
 * Strings that ingest writes and the import status reads. core:data cannot depend on :ingest, so
 * the values are repeated here and `ImportStatusCouplingTest` in :ingest fails if either side drifts.
 */
object ImportStatusRules {
    /** `settings.key` that ingest writes with a `PassBAvailabilityState` value. */
    const val PASS_B_STATE_KEY = "pass_b_state"

    /** `PassBAvailabilityState.WAITING_FOR_CONSTRAINTS`: Pass B is held back until charging and idle. */
    const val PASS_B_WAITING_FOR_CONSTRAINTS = "waiting_for_charging_and_idle"

    /**
     * `import_failures.stage` values Pass A never retries (`TwoPassIngestionEngine.PASS_A_UNSUPPORTED_STAGE`,
     * `PASS_A_LOCKED_STAGE`, `PASS_A_UNREADABLE_STAGE`; the same three `IngestionWorker` skips when it
     * picks work). A document with one of these will never finish Pass A, so it must not count as pending.
     * `pass_a_unavailable`, `pass_a` and `pass_a_deferred` are retried after a back-off, so they stay pending.
     */
    val PERMANENT_PASS_A_FAILURE_STAGES: List<String> =
        listOf("pass_a_unsupported", "pass_a_locked", "pass_a_unreadable")
}

/** What the database says about live (not soft-deleted) documents. Read in one query. */
internal data class ImportCounts(
    val liveDocuments: Int,
    /** Documents with `pass_a_done_at`. */
    val passADone: Int,
    /** Of [passADone], the ones that also have `pass_b_done_at`. */
    val passBDone: Int,
    /** Documents without `pass_a_done_at` whose failure will never be retried. */
    val permanentlyFailed: Int,
    /** `settings.pass_b_state`, or null when never written. */
    val passBState: String?
)

/**
 * Pass A counts what can still be read: a document that failed for good is shown under "skipped"
 * instead of keeping the first pass at "Reading 497 of 500" forever. Pass B counts the documents
 * the first pass finished, and a document is done when the semantic index stamped `pass_b_done_at`.
 */
internal fun importStatusOf(counts: ImportCounts, failedFiles: List<FailedFileItem>): ImportStatusState {
    val passATotal = (counts.liveDocuments - counts.permanentlyFailed).coerceAtLeast(0)
    val passACurrent = counts.passADone.coerceAtMost(passATotal)
    val passBTotal = counts.passADone
    val passBCurrent = counts.passBDone.coerceAtMost(passBTotal)
    val isPassBCompleted = passBCurrent >= passBTotal
    return ImportStatusState(
        passACurrent = passACurrent,
        passATotal = passATotal,
        passBCurrent = passBCurrent,
        passBTotal = passBTotal,
        isPassACompleted = passACurrent >= passATotal,
        isPassBCompleted = isPassBCompleted,
        isPausedOnCharger = !isPassBCompleted && counts.passBState == ImportStatusRules.PASS_B_WAITING_FOR_CONSTRAINTS,
        totalDocuments = counts.liveDocuments,
        failedFiles = failedFiles
    )
}
