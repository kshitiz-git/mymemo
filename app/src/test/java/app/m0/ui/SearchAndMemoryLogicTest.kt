package app.m0.ui

import app.m0.core.design.component.deleteDocumentMessage
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ExtractedField
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.ImportStatusState
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryKind
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.repository.DocumentDeletionImpact
import app.m0.feature.memory.emptyFilterMessage
import app.m0.feature.memory.filterMemories
import app.m0.feature.memory.indexingProgressOf
import app.m0.feature.search.formatItemCount
import app.m0.feature.search.groupByCategory
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pure logic of the Search and Memory screens. It lives in :app because the Compose library modules
 * cannot resolve their own unit-test runtime classpath in the offline build (their runtime AARs are
 * not in the Gradle cache), while :app can.
 */
class SearchAndMemoryLogicTest {

    // ---- Search: item count and category groups -------------------------------------------

    private fun result(id: String, category: Category) = SearchResultItem(
        id = "sr_$id",
        documentId = "doc_$id",
        filename = "$id.pdf",
        category = category,
        fileType = FileType.PDF,
        matchedSnippet = "",
        matchStartIndex = 0,
        matchEndIndex = 0,
        dateFormatted = "Recently"
    )

    @Test
    fun `item count is singular for one and grouped by thousands`() {
        assertEquals("0 items", formatItemCount(0, Locale.US))
        assertEquals("1 item", formatItemCount(1, Locale.US))
        assertEquals("24 items", formatItemCount(24, Locale.US))
        assertEquals("1,284 items", formatItemCount(1284, Locale.US))
    }

    @Test
    fun `groups follow first appearance and keep relevance order inside a group`() {
        val groups = groupByCategory(
            listOf(
                result("a", Category.Bank),
                result("b", Category.IDs),
                result("c", Category.Bank),
                result("d", Category.Business),
                result("e", Category.IDs)
            )
        )

        assertEquals(listOf(Category.Bank, Category.IDs, Category.Business), groups.map { it.category })
        assertEquals(listOf("sr_a", "sr_c"), groups[0].items.map { it.id })
        assertEquals(listOf("sr_b", "sr_e"), groups[1].items.map { it.id })
        assertEquals(listOf("sr_d"), groups[2].items.map { it.id })
    }

    @Test
    fun `no results gives no groups`() {
        assertEquals(emptyList(), groupByCategory(emptyList()))
    }

    // ---- Memory: search within, empty message, indexing banner ----------------------------

    private fun card(
        id: String,
        title: String,
        category: Category,
        subtitle: String = "",
        rawText: String? = null,
        fields: List<ExtractedField> = emptyList()
    ) = MemoryItem(
        id = id,
        title = title,
        subtitle = subtitle,
        category = category,
        kind = MemoryKind.DocumentWithEntities,
        addedDateFormatted = "Recently",
        extractedFields = fields,
        rawText = rawText
    )

    private val gst = card(
        "doc_1", "GST certificate.pdf", Category.Business,
        fields = listOf(ExtractedField("e1", "GSTIN", "27AAPFU0939F1ZV"))
    )
    private val passbook = card("doc_2", "HDFC passbook", Category.Bank, subtitle = "Savings account")
    private val note = card("mem_3", "Saved note", Category.Notes, rawText = "wifi password is blue42tiger")
    private val cards = listOf(gst, passbook, note)

    @Test
    fun `blank query and no category keep every card`() {
        assertEquals(cards, filterMemories(cards, null, ""))
        assertEquals(cards, filterMemories(cards, null, "   "))
    }

    @Test
    fun `memory search matches the title case insensitively`() {
        assertEquals(listOf(passbook), filterMemories(cards, null, "hdfc"))
        assertEquals(listOf(passbook), filterMemories(cards, null, "PASSBOOK"))
    }

    @Test
    fun `memory search matches extracted values, note text and subtitle`() {
        assertEquals(listOf(gst), filterMemories(cards, null, "27aapfu"))
        assertEquals(listOf(note), filterMemories(cards, null, "blue42"))
        assertEquals(listOf(passbook), filterMemories(cards, null, "savings"))
    }

    @Test
    fun `every word of the memory query must match`() {
        assertEquals(listOf(passbook), filterMemories(cards, null, "hdfc savings"))
        assertEquals(emptyList(), filterMemories(cards, null, "hdfc gstin"))
    }

    @Test
    fun `category narrows together with the memory query`() {
        assertEquals(listOf(gst), filterMemories(cards, Category.Business, ""))
        assertEquals(emptyList(), filterMemories(cards, Category.Bank, "gst"))
        assertEquals(listOf(passbook), filterMemories(cards, Category.Bank, "hdfc"))
    }

    @Test
    fun `memory empty message names the query and the category`() {
        assertEquals("Nothing matches \"xyz\".", emptyFilterMessage("  xyz ", null))
        assertEquals("Nothing in Bank yet.", emptyFilterMessage("", Category.Bank))
        assertEquals("Nothing matches \"xyz\" in Bank.", emptyFilterMessage("xyz", Category.Bank))
    }

    @Test
    fun `indexing banner shows only while Pass A is still reading`() {
        assertEquals(220 to 500, indexingProgressOf(ImportStatusState(passACurrent = 220, passATotal = 500)))
        assertNull(indexingProgressOf(ImportStatusState(passACurrent = 500, passATotal = 500, isPassACompleted = true)))
        assertNull(indexingProgressOf(ImportStatusState()))
    }

    // ---- D1: what goes with a deleted document, in numbers --------------------------------

    @Test
    fun `single document states details and memories in numbers`() {
        val message = deleteDocumentMessage(
            "gst.pdf", 1,
            DocumentDeletionImpact(documents = 1, extractedValues = 3, memories = 1, originalFiles = 1)
        )
        assertEquals(
            "\"gst.pdf\" will be permanently deleted from this phone, together with 3 extracted details and 1 memory. " +
                "The original file stays in its folder, so a re-scan can add it again.",
            message
        )
    }

    @Test
    fun `one detail and several memories use the right plural`() {
        val message = deleteDocumentMessage(
            "a.pdf", 1,
            DocumentDeletionImpact(documents = 1, extractedValues = 1, memories = 2, originalFiles = 1)
        )
        assertEquals(
            "\"a.pdf\" will be permanently deleted from this phone, together with 1 extracted detail and 2 memories. " +
                "The original file stays in its folder, so a re-scan can add it again.",
            message
        )
    }

    @Test
    fun `nothing attached says only that the document goes`() {
        val message = deleteDocumentMessage(
            "plain.txt", 1,
            DocumentDeletionImpact(documents = 1, extractedValues = 0, memories = 0, originalFiles = 1)
        )
        assertEquals(
            "\"plain.txt\" will be permanently deleted from this phone. " +
                "The original file stays in its folder, so a re-scan can add it again.",
            message
        )
    }

    @Test
    fun `bulk delete names the count and the plural originals`() {
        val message = deleteDocumentMessage(
            "ignored.pdf", 5,
            DocumentDeletionImpact(documents = 5, extractedValues = 12, memories = 0, originalFiles = 5)
        )
        assertEquals(
            "5 documents will be permanently deleted from this phone, together with 12 extracted details. " +
                "The original files stay in their folders, so a re-scan can add them again.",
            message
        )
    }

    @Test
    fun `a typed note has no original file to mention`() {
        val message = deleteDocumentMessage(
            "Saved note", 1,
            DocumentDeletionImpact(documents = 1, extractedValues = 0, memories = 1, originalFiles = 0)
        )
        assertEquals("\"Saved note\" will be permanently deleted from this phone, together with 1 memory.", message)
    }

    @Test
    fun `an uncounted delete does not claim a number or an original`() {
        assertEquals(
            "\"x.pdf\" will be permanently deleted from this phone, together with anything extracted or remembered from it.",
            deleteDocumentMessage("x.pdf", 1, null)
        )
        assertEquals(
            "3 documents will be permanently deleted from this phone, together with anything extracted or remembered from them.",
            deleteDocumentMessage("x.pdf", 3, null)
        )
    }
}
