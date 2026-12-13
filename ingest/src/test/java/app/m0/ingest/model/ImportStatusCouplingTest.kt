package app.m0.ingest.model

import app.m0.core.data.repository.ImportStatusRules
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.ingest.worker.IngestionScheduler
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * core:data cannot depend on :ingest, so the import status screen repeats the strings ingest writes.
 * These fail the build when the two copies drift.
 */
class ImportStatusCouplingTest {

    @Test
    fun passBStateKeyAndWaitingValueMatchWhatIngestWrites() {
        assertEquals(ImportStatusRules.PASS_B_STATE_KEY, TwoPassIngestionEngine.PASS_B_STATE_KEY)
        assertEquals(ImportStatusRules.PASS_B_STATE_KEY, IngestionScheduler.PASS_B_STATE_KEY)
        assertEquals(
            ImportStatusRules.PASS_B_WAITING_FOR_CONSTRAINTS,
            PassBAvailabilityState.WAITING_FOR_CONSTRAINTS
        )
    }

    @Test
    fun permanentPassAFailureStagesMatchTheStagesIngestNeverRetries() {
        assertEquals(
            setOf(
                TwoPassIngestionEngine.PASS_A_UNSUPPORTED_STAGE,
                TwoPassIngestionEngine.PASS_A_LOCKED_STAGE,
                TwoPassIngestionEngine.PASS_A_UNREADABLE_STAGE
            ),
            ImportStatusRules.PERMANENT_PASS_A_FAILURE_STAGES.toSet()
        )
    }
}
