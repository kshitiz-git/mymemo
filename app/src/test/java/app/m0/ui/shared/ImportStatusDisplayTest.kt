package app.m0.ui.shared

import app.m0.core.domain.model.FailedFileItem
import app.m0.core.domain.model.ImportStatusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The X4 states in SCREEN_INVENTORY section 6.4. */
class ImportStatusDisplayTest {

    @Test
    fun `first pass running shows a real count`() {
        val display = importStatusDisplay(ImportStatusState(passACurrent = 220, passATotal = 500))
        assertEquals("Reading 220 of 500", display.headline)
        assertNull(display.detail)
        assertFalse(display.canRunNow)
    }

    @Test
    fun `second pass running says getting smarter with its own count`() {
        val display = importStatusDisplay(
            ImportStatusState(
                passACurrent = 500, passATotal = 500, isPassACompleted = true,
                passBCurrent = 80, passBTotal = 500, isPassBCompleted = false
            )
        )
        assertEquals("Ready — 500 documents", display.headline)
        assertEquals("Getting smarter, 80/500", display.detail)
        assertFalse(display.canRunNow)
    }

    @Test
    fun `paused on the charger offers Run now anyway`() {
        val display = importStatusDisplay(
            ImportStatusState(
                passACurrent = 500, passATotal = 500, isPassACompleted = true,
                passBCurrent = 80, passBTotal = 500, isPassBCompleted = false, isPausedOnCharger = true
            )
        )
        assertEquals("Waiting for charger", display.detail)
        assertTrue(display.canRunNow)
    }

    @Test
    fun `complete shows the count and how many were skipped`() {
        val failures = listOf(FailedFileItem("a.pdf", "/a", "Password protected"), FailedFileItem("b.jpg", "/b", "Unreadable"))
        val display = importStatusDisplay(
            ImportStatusState(
                passACurrent = 10, passATotal = 10, isPassACompleted = true,
                passBCurrent = 10, passBTotal = 10, isPassBCompleted = true, failedFiles = failures
            )
        )
        assertEquals("Ready — 10 documents", display.headline)
        assertNull(display.detail)
        assertEquals("2 skipped", display.skippedSummary)
    }

    @Test
    fun `one document is singular and an empty library says so`() {
        assertEquals(
            "Ready — 1 document",
            importStatusDisplay(ImportStatusState(passACurrent = 1, passATotal = 1, isPassACompleted = true)).headline
        )
        assertEquals("No documents yet", importStatusDisplay(ImportStatusState(isPassACompleted = true)).headline)
    }

    @Test
    fun `no local model means no run button and a plain sentence`() {
        val display = importStatusDisplay(
            ImportStatusState(
                passACurrent = 5, passATotal = 5, isPassACompleted = true,
                passBCurrent = 0, passBTotal = 5, isPassBCompleted = false, isPausedOnCharger = true,
                failedFiles = listOf(FailedFileItem("x", "/x", "Local embedding model asset is not installed"))
            )
        )
        assertFalse(display.canRunNow)
        assertEquals("Keyword search is ready. Search by meaning is off.", display.detail)
    }
}
