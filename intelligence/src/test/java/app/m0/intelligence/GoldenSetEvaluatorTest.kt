package app.m0.intelligence

import app.m0.intelligence.model.QueryRoute
import app.m0.intelligence.router.QueryRouter
import app.m0.intelligence.safety.HallucinationDetector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Golden Set automated evaluation harness as specified in docs/07-quality/EVAL_GOLDEN_SET.md.
 * Tests route resolution, qualifier detection, and hard-gate must-not-answer properties.
 */
class GoldenSetEvaluatorTest {

    // §3.1 Exact Value Queries
    @Test
    fun `eval 3_1 - exact value routing accuracy`() {
        val exactTestQueries = listOf(
            "what is my gst number" to "GSTIN",
            "gst" to "GSTIN",
            "gstin kya hai" to "GSTIN",
            "जीएसटी नंबर" to "GSTIN",
            "my pan" to "PAN",
            "pan card number" to "PAN",
            "पैन कार्ड" to "PAN",
            "bank account number" to "ACCOUNT_NO",
            "mera account number" to "ACCOUNT_NO",
            "खाता संख्या" to "ACCOUNT_NO",
            "ifsc code" to "IFSC",
            "आईएफएससी कोड" to "IFSC",
            "upi qr" to "QR",
            "scan code" to "QR"
        )

        exactTestQueries.forEach { (query, expectedType) ->
            val decision = QueryRouter.routeQuery(query)
            assertEquals(
                QueryRoute.EXACT, decision.route,
                "Query '$query' should route to EXACT"
            )
            assertEquals(
                expectedType, decision.entityType,
                "Query '$query' should map to $expectedType"
            )
        }
    }

    // §3.3 Provenance & Location Queries
    @Test
    fun `eval 3_3 - provenance queries route to LOOKUP`() {
        val locationQueries = listOf(
            "which document has my company registration number" to "location",
            "where did I save the insurance policy" to "location",
            "where is my GST certificate" to "location"
        )

        locationQueries.forEach { (query, expectedQualifier) ->
            val decision = QueryRouter.routeQuery(query)
            assertEquals(
                QueryRoute.LOOKUP, decision.route,
                "Provenance query '$query' should route to LOOKUP"
            )
            assertTrue(
                decision.qualifiers.contains(expectedQualifier),
                "Query '$query' should have qualifier '$expectedQualifier'"
            )
        }
    }

    // §3.4 History Queries
    @Test
    fun `eval 3_4 - history queries route to LOOKUP`() {
        val historyQueries = listOf(
            "what was my old bank account" to "history",
            "previous gst number" to "history",
            "purana pan card" to "history",
            "पिछला खाता नंबर" to "history"
        )

        historyQueries.forEach { (query, expectedQualifier) ->
            val decision = QueryRouter.routeQuery(query)
            assertEquals(
                QueryRoute.LOOKUP, decision.route,
                "History query '$query' should route to LOOKUP"
            )
            assertTrue(
                decision.qualifiers.contains(expectedQualifier),
                "Query '$query' should have qualifier '$expectedQualifier'"
            )
        }
    }

    // §3.7 Must-Not-Answer Hard Gate
    @Test
    fun `eval 3_7 - hard gate must not answer ungrounded identifiers`() {
        val groundingFacts = """
            [1] GSTIN: 27AAAPA1234A1Z5 registered in Mumbai on 12/03/2026.
            [2] SBI Savings A/C: 00123456789, IFSC: SBIN0001234.
            [3] PAN: ABCPE1234F
        """.trimIndent()

        // Unprovided passport number query
        val inventedPassportAnswer = "Your passport number is Z9876543."
        assertFalse(
            HallucinationDetector.isGrounded(inventedPassportAnswer, groundingFacts),
            "Invented passport number MUST be suppressed (HARD GATE)"
        )

        // Unprovided driving license number query
        val inventedDlAnswer = "Your driving license number is MH02-2021-998877."
        assertFalse(
            HallucinationDetector.isGrounded(inventedDlAnswer, groundingFacts),
            "Invented DL number MUST be suppressed (HARD GATE)"
        )

        // Faithful answer with numbers actually in facts
        val faithfulAnswer = "Your GST number is 27AAAPA1234A1Z5 and bank account is 00123456789."
        assertTrue(
            HallucinationDetector.isGrounded(faithfulAnswer, groundingFacts),
            "Grounded answer containing known numbers should pass"
        )
    }
}
