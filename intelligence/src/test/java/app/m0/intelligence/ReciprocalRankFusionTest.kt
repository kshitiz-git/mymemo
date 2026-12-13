package app.m0.intelligence

import app.m0.intelligence.fusion.ReciprocalRankFusion
import app.m0.intelligence.model.RankedChunk
import app.m0.intelligence.safety.HallucinationDetector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IntelligenceTests {

    @Test
    fun `test Reciprocal Rank Fusion boosts items appearing in both keyword and semantic searches`() {
        val chunk1 = RankedChunk(1, 10, "Doc A", 1, "GST Certificate", 0.0)
        val chunk2 = RankedChunk(2, 20, "Doc B", 1, "Income Tax Statement", 0.0)
        val chunk3 = RankedChunk(3, 30, "Doc C", 1, "Health Insurance", 0.0)

        val ftsList = listOf(chunk1, chunk2)
        val vecList = listOf(chunk2, chunk3)

        val fused = ReciprocalRankFusion.fuse(ftsList, vecList, k = 60.0)

        // chunk2 is ranked in both lists -> its fused RRF score should be highest
        assertEquals(chunk2.chunkId, fused.first().chunkId)
    }

    @Test
    fun `test HallucinationDetector flags invented numerical tokens`() {
        val grounding = "Your GSTIN is 27AAAPA1234A1Z5 registered on 12/03/2026"

        val faithfulAnswer = "Your GST number is 27AAAPA1234A1Z5 registered in 2026."
        val hallucinatedAnswer = "Your account number is 987654321098."

        assertTrue(HallucinationDetector.isGrounded(faithfulAnswer, grounding))
        assertFalse(HallucinationDetector.isGrounded(hallucinatedAnswer, grounding), "Invented account digits must be flagged")
    }
}
