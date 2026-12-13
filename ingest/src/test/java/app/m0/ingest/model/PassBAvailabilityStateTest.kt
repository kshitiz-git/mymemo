package app.m0.ingest.model

import kotlin.test.Test
import kotlin.test.assertEquals

class PassBAvailabilityStateTest {

    @Test
    fun clearsChargingWaitWhenNoEligibleDocumentsExist() {
        assertEquals(
            PassBAvailabilityState.NO_ELIGIBLE_DOCUMENTS,
            PassBAvailabilityState.afterAvailabilityCheck(0)
        )
    }

    @Test
    fun recordsModelUnavailableOnlyWhenThereIsEligibleWork() {
        assertEquals(
            PassBAvailabilityState.MODEL_UNAVAILABLE,
            PassBAvailabilityState.afterAvailabilityCheck(1)
        )
    }
}
