package app.m0.intelligence

import app.m0.intelligence.model.QueryRoute
import app.m0.intelligence.router.QueryRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QueryRouterTest {

    @Test
    fun `test exact queries route to EXACT`() {
        val gstDecision = QueryRouter.routeQuery("what is my GST number?")
        assertEquals(QueryRoute.EXACT, gstDecision.route)
        assertEquals("GSTIN", gstDecision.entityType)

        val panDecision = QueryRouter.routeQuery("PAN card")
        assertEquals(QueryRoute.EXACT, panDecision.route)
        assertEquals("PAN", panDecision.entityType)

        val hindiAadhaarDecision = QueryRouter.routeQuery("मेरा आधार कार्ड")
        assertEquals(QueryRoute.EXACT, hindiAadhaarDecision.route)
        assertEquals("AADHAAR", hindiAadhaarDecision.entityType)
    }

    @Test
    fun `test qualified queries route to LOOKUP`() {
        val historyDecision = QueryRouter.routeQuery("what was my old bank account?")
        assertEquals(QueryRoute.LOOKUP, historyDecision.route)
        assertTrue(historyDecision.qualifiers.contains("history"))

        val locationDecision = QueryRouter.routeQuery("which file has my GST?")
        assertEquals(QueryRoute.LOOKUP, locationDecision.route)
        assertTrue(locationDecision.qualifiers.contains("location"))
    }

    @Test
    fun `an amount question that names an identifier word is not an identifier question`() {
        // Answered with the account number on the phone, 2026-11-22.
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("mere PPF account mein kitna balance hai").route)
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("how much balance is in my account?").route)
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("GST kitna laga").route)
        assertEquals(QueryRoute.EXACT, QueryRouter.routeQuery("mera account number kya hai").route)
    }

    @Test
    fun `an identifier question about another person never takes the exact route`() {
        // The exact route has no holder name, so it answered "wife's PAN" with the user's own PAN.
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("what is my wife's pan").route)
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("papa ka aadhaar number").route)
        assertEquals(QueryRoute.VAGUE, QueryRouter.routeQuery("पत्नी का पैन").route)
        assertEquals(QueryRoute.EXACT, QueryRouter.routeQuery("what is my pan").route)
        assertEquals(QueryRoute.EXACT, QueryRouter.routeQuery("मेरा पैन").route)
    }

    @Test
    fun `test unmapped natural language queries route to VAGUE`() {
        val vagueDecision = QueryRouter.routeQuery("how much did I spend on office rent last quarter?")
        assertEquals(QueryRoute.VAGUE, vagueDecision.route)
    }
}
