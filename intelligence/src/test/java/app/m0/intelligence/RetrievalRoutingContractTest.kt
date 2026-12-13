package app.m0.intelligence

import app.m0.intelligence.engine.LocalKeywordFtsQuery
import app.m0.intelligence.inference.EmbeddingGemmaRuntimeAvailability
import app.m0.intelligence.inference.LocalGeneratorRuntimeAvailability
import app.m0.intelligence.model.QueryRoute
import app.m0.intelligence.router.QueryRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RetrievalRoutingContractTest {

    @Test
    fun `database aliases are normalised and route without a model`() {
        val decision = QueryRouter.routeQuery(
            rawQuery = "what is my tax registration?",
            dynamicAliases = mapOf("Tax Registration" to "GSTIN")
        )

        assertEquals(QueryRoute.EXACT, decision.route)
        assertEquals("GSTIN", decision.entityType)
    }

    @Test
    fun `document provenance question without typed alias is local lookup`() {
        val decision = QueryRouter.routeQuery("where is my insurance policy?")

        assertEquals(QueryRoute.LOOKUP, decision.route)
        assertEquals(null, decision.entityType)
        assertEquals(listOf("location"), decision.qualifiers)
    }

    @Test
    fun `real devanagari aliases use deterministic phrase matching`() {
        val decision = QueryRouter.routeQuery("\u092e\u0947\u0930\u093e \u091c\u0940\u090f\u0938\u091f\u0940 \u0928\u0902\u092c\u0930")

        assertEquals(QueryRoute.EXACT, decision.route)
        assertEquals("GSTIN", decision.entityType)
    }

    @Test
    fun `fts expression removes question filler and cannot accept match operators`() {
        assertEquals("meeting*", LocalKeywordFtsQuery.prepare("when is my meeting?"))
        assertEquals("invoice* drop* table*", LocalKeywordFtsQuery.prepare("invoice: drop table"))
        assertNull(LocalKeywordFtsQuery.prepare("  "))
    }

    @Test
    fun `fts expression preserves Devanagari marks and removes Hindi filler`() {
        assertEquals(
            "\u092c\u0940\u092e\u093e* \u092a\u0949\u0932\u093f\u0938\u0940*",
            LocalKeywordFtsQuery.prepare(
                "\u092e\u0947\u0930\u093e \u092c\u0940\u092e\u093e \u092a\u0949\u0932\u093f\u0938\u0940 \u0915\u0939\u093e\u0901 \u0939\u0948\u0964"
            )
        )
    }

    @Test
    fun `a Hinglish word is also searched as the English word the document uses`() {
        // q30 of the made-up benchmark: the agreement says "Monthly Rent", the question "kiraya".
        val question = "mere flat ka kiraya kitna hai"
        assertEquals("flat* kiraya*", LocalKeywordFtsQuery.prepare(question))
        assertEquals(listOf(listOf("flat*"), listOf("kiraya*", "rent*")), LocalKeywordFtsQuery.termGroups(question))
        assertEquals("flat* rent*", LocalKeywordFtsQuery.translated(question))
        assertNull(LocalKeywordFtsQuery.translated("september salary slip net pay"))
    }

    @Test
    fun `a Hindi word is bridged too and Hindi question words are filler`() {
        // "मेरा किराया कितना है" : कितना was a required search term before 2026-11-24.
        val question = "मेरा किराया कितना है"
        assertEquals("किराया*", LocalKeywordFtsQuery.prepare(question))
        assertEquals("rent*", LocalKeywordFtsQuery.translated(question))
    }

    @Test
    fun `semantic and generator runtimes are explicitly unavailable without assets`() {
        assertFalse(EmbeddingGemmaRuntimeAvailability.IS_AVAILABLE)
        assertFalse(LocalGeneratorRuntimeAvailability.IS_AVAILABLE)
    }
}
