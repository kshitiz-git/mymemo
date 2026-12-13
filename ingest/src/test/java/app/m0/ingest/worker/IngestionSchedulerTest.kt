package app.m0.ingest.worker

import kotlin.test.Test
import kotlin.test.assertEquals

class IngestionSchedulerTest {

    @Test
    fun `personal build scan work carries the unlimited local entitlement marker`() {
        assertEquals(
            "true",
            IngestionScheduler.scanInputData(isPersonalBuild = true)
                .getString(IngestionScheduler.INPUT_PERSONAL_BUILD)
        )
    }

    @Test
    fun `a folder sync scan is marked quiet and an explicit scan is not`() {
        assertEquals(
            true,
            IngestionScheduler.scanInputData(isPersonalBuild = false, quiet = true)
                .getBoolean(IngestionScheduler.INPUT_QUIET_SYNC, false)
        )
        assertEquals(
            false,
            IngestionScheduler.scanInputData(isPersonalBuild = false)
                .getBoolean(IngestionScheduler.INPUT_QUIET_SYNC, true)
        )
    }

    @Test
    fun `commercial build scan work carries no personal entitlement marker`() {
        assertEquals(
            "false",
            IngestionScheduler.scanInputData(isPersonalBuild = false)
                .getString(IngestionScheduler.INPUT_PERSONAL_BUILD)
        )
    }
}
