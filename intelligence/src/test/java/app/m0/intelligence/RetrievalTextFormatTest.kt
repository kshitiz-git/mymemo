package app.m0.intelligence

import app.m0.intelligence.engine.LocalKeywordFtsQuery
import app.m0.intelligence.inference.EmbeddingGemmaPrompts
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetrievalTextFormatTest {

    private fun chunk(id: Long) =
        RankedChunk(chunkId = id, documentId = id, documentName = "f$id", page = null, text = "t$id", score = 0.0)

    @Test
    fun `EmbeddingGemma prompts follow the model card defaults`() {
        assertEquals("task: search result | query: passport expiry", EmbeddingGemmaPrompts.query("passport expiry"))
        assertEquals("title: none | text: hello", EmbeddingGemmaPrompts.document(null, "hello"))
        assertEquals("title: none | text: hello", EmbeddingGemmaPrompts.document("  ", "hello"))
        // A pipe in a file name would read as a field separator, so it is replaced.
        assertEquals("title: a b.pdf | text: x", EmbeddingGemmaPrompts.document("a|b.pdf", "x"))
    }

    @Test
    fun `prompts apply only to EmbeddingGemma files`() {
        assertTrue(EmbeddingGemmaPrompts.appliesTo("embeddinggemma-300M-Q8_0.gguf"))
        assertTrue(EmbeddingGemmaPrompts.appliesTo("other.gguf", "bundled_embeddinggemma"))
        assertTrue(EmbeddingGemmaPrompts.appliesTo("Embedding-Gemma-300m.gguf"))
        assertFalse(EmbeddingGemmaPrompts.appliesTo("nomic-embed-text-v1.5.gguf", "user_model_7"))
    }

    @Test
    fun `strict FTS expression is unchanged and terms are de-duplicated`() {
        assertEquals("passport* expiry*", LocalKeywordFtsQuery.prepare("what is my passport expiry"))
        assertEquals(listOf("passport*", "expiry*"), LocalKeywordFtsQuery.terms("passport expiry passport"))
        assertEquals(null, LocalKeywordFtsQuery.prepare("   "))
    }

    @Test
    fun `term coverage ranks chunks matching more words first`() {
        val passportHits = listOf(chunk(1), chunk(2), chunk(3))
        val expiryHits = listOf(chunk(3), chunk(4))
        val renewalHits = listOf(chunk(5), chunk(3), chunk(2))

        val ranked = LocalKeywordFtsQuery.rankByTermCoverage(listOf(passportHits, expiryHits, renewalHits))

        // Chunk 3 has all three words; chunk 2 two; then single-word chunks by their best rank.
        assertEquals(listOf(3L, 2L, 1L, 5L, 4L), ranked.map { it.chunkId })
    }
}
