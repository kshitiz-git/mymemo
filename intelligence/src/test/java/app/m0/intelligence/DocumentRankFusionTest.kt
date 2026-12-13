package app.m0.intelligence

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem
import app.m0.intelligence.fusion.DocumentRankFusion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DocumentRankFusionTest {

    private fun item(id: String, snippet: String = "", start: Int = 0, end: Int = 0) = SearchResultItem(
        id = "sr_$id",
        documentId = "doc_$id",
        filename = "$id.pdf",
        category = Category.Bank,
        fileType = FileType.PDF,
        matchedSnippet = snippet,
        matchStartIndex = start,
        matchEndIndex = end,
        dateFormatted = "Recently"
    )

    private fun ids(items: List<SearchResultItem>) = items.map { it.documentId.removePrefix("doc_") }

    @Test
    fun `a document in both lists beats one in a single list`() {
        val fused = DocumentRankFusion.fuse(
            keyword = listOf(item("a"), item("b"), item("c")),
            semantic = listOf(item("c"), item("d"))
        )
        // c: 1/63 + 1/61, a: 1/61, b and d: 1/62.
        assertEquals(listOf("c", "a"), ids(fused).take(2))
        assertEquals(setOf("b", "d"), ids(fused).drop(2).toSet())
    }

    @Test
    fun `a semantic-only document is a result with its own item`() {
        val onlySemantic = item("s", snippet = "from the vector leg")
        val fused = DocumentRankFusion.fuse(listOf(item("a")), listOf(onlySemantic))
        assertEquals(listOf("a", "s"), ids(fused))
        assertEquals(onlySemantic, fused.last())
    }

    @Test
    fun `the keyword item with its highlight wins for a document in both lists`() {
        val highlighted = item("a", snippet = "the GST number", start = 4, end = 7)
        val plain = item("a", snippet = "chunk text from the vector leg")
        val fused = DocumentRankFusion.fuse(listOf(highlighted), listOf(plain))
        assertEquals(listOf(highlighted), fused)
    }

    @Test
    fun `with no semantic hits the keyword order is unchanged`() {
        val keyword = listOf(item("x"), item("y"), item("z"))
        assertEquals(keyword, DocumentRankFusion.fuse(keyword, emptyList()))
    }

    @Test
    fun `with no keyword hits the semantic order is kept`() {
        val semantic = listOf(item("p"), item("q"))
        assertEquals(semantic, DocumentRankFusion.fuse(emptyList(), semantic))
    }

    @Test
    fun `a document repeated inside one list counts once`() {
        // Counted once, a sits at keyword rank 2 (1/62) and trails x and y (1/61 each). Counted at
        // both ranks it would score 1/62 + 1/63 and jump to first.
        val fused = DocumentRankFusion.fuse(
            keyword = listOf(item("x"), item("a"), item("a")),
            semantic = listOf(item("y"))
        )
        assertEquals(3, fused.size)
        assertEquals("a", ids(fused).last())
        assertTrue(ids(fused).take(2).toSet() == setOf("x", "y"))
    }
}
