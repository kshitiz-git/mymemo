package app.m0.core.data.repository

import app.m0.core.domain.model.FailedFileItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImportStatusCountsTest {

    private fun counts(
        live: Int,
        passA: Int,
        passB: Int = 0,
        failedForGood: Int = 0,
        state: String? = null
    ) = ImportCounts(live, passA, passB, failedForGood, state)

    @Test
    fun `pass B counts the documents the semantic index finished, not the pass A count`() {
        val status = importStatusOf(counts(live = 10, passA = 10, passB = 4), emptyList())

        assertEquals(4, status.passBCurrent)
        assertEquals(10, status.passBTotal)
        assertFalse(status.isPassBCompleted)
        assertTrue(status.isPassACompleted)
    }

    @Test
    fun `pass B is complete only when every first-pass document has its stamp`() {
        val status = importStatusOf(counts(live = 3, passA = 3, passB = 3), emptyList())

        assertTrue(status.isPassBCompleted)
        assertFalse(status.isPausedOnCharger)
    }

    @Test
    fun `a document that failed for good does not keep pass A pending`() {
        val skipped = listOf(FailedFileItem("locked.pdf", "content://x/1", "Password protected"))
        val status = importStatusOf(counts(live = 5, passA = 4, passB = 4, failedForGood = 1), skipped)

        assertEquals(4, status.passATotal)
        assertEquals(4, status.passACurrent)
        assertTrue(status.isPassACompleted)
        assertEquals(skipped, status.failedFiles)
    }

    @Test
    fun `a document still being read stays pending`() {
        val status = importStatusOf(counts(live = 5, passA = 3), emptyList())

        assertEquals(5, status.passATotal)
        assertEquals(3, status.passACurrent)
        assertFalse(status.isPassACompleted)
    }

    @Test
    fun `waiting for charging and idle sets the paused flag while pass B has work`() {
        val status = importStatusOf(
            counts(live = 6, passA = 6, passB = 1, state = ImportStatusRules.PASS_B_WAITING_FOR_CONSTRAINTS),
            emptyList()
        )

        assertTrue(status.isPausedOnCharger)
    }

    @Test
    fun `other pass B states do not claim the charger is the reason`() {
        listOf("model_unavailable", "no_eligible_documents", null).forEach { state ->
            val status = importStatusOf(counts(live = 6, passA = 6, state = state), emptyList())
            assertFalse(status.isPausedOnCharger, "state=$state")
        }
    }

    @Test
    fun `a stale waiting state is not shown once pass B has nothing left`() {
        val status = importStatusOf(
            counts(live = 2, passA = 2, passB = 2, state = ImportStatusRules.PASS_B_WAITING_FOR_CONSTRAINTS),
            emptyList()
        )

        assertFalse(status.isPausedOnCharger)
    }

    @Test
    fun `an empty library is complete with zero totals`() {
        val status = importStatusOf(counts(live = 0, passA = 0), emptyList())

        assertEquals(0, status.passATotal)
        assertTrue(status.isPassACompleted)
        assertTrue(status.isPassBCompleted)
    }

    @Test
    fun `a library of only permanent failures reads as no documents with the failures listed`() {
        val skipped = listOf(FailedFileItem("a", "u", "Unsupported"))
        val status = importStatusOf(counts(live = 1, passA = 0, failedForGood = 1), skipped)

        assertEquals(0, status.passATotal)
        assertTrue(status.isPassACompleted)
        assertEquals(1, status.failedFiles.size)
    }
}
