package app.m0.ui

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ChatProvenance
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryKind
import app.m0.core.domain.model.MemoryType
import app.m0.core.domain.model.SourceProvenance
import app.m0.feature.memory.DOCUMENTS_GROUP_TITLE
import app.m0.feature.memory.MemoryGroup
import app.m0.feature.memory.forgetTopicSummary
import app.m0.feature.memory.groupMemoriesByType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure logic of the Memory tab's kind groups and the forget-topic dialog. See [SearchAndMemoryLogicTest] for why it lives in :app. */
class MemoryTabGroupingTest {

    private fun item(id: String, type: MemoryType?, learned: Boolean = false) = MemoryItem(
        id = id,
        title = id,
        category = Category.Notes,
        kind = if (type == null) MemoryKind.DocumentWithoutEntities else MemoryKind.TypedMemory,
        addedDateFormatted = "",
        memoryType = type,
        isLearned = learned
    )

    @Test
    fun `groups follow the order Explicit, About you, Preferences, Projects, Notes, Documents`() {
        val groups = groupMemoriesByType(
            listOf(
                item("doc_1", null),
                item("mem_1", MemoryType.Note),
                item("mem_2", MemoryType.Project),
                item("mem_3", MemoryType.Preference),
                item("mem_4", MemoryType.Identity),
                item("mem_5", MemoryType.Explicit)
            )
        )
        assertEquals(
            listOf("Explicit", "About you", "Preferences", "Projects", "Notes", DOCUMENTS_GROUP_TITLE),
            groups.map(MemoryGroup::title)
        )
    }

    @Test
    fun `empty groups are left out and the incoming order is kept inside a group`() {
        val groups = groupMemoriesByType(
            listOf(
                item("mem_9", MemoryType.Note),
                item("mem_2", MemoryType.Preference),
                item("mem_7", MemoryType.Note),
                item("mem_1", MemoryType.Preference)
            )
        )
        assertEquals(listOf("Preferences", "Notes"), groups.map(MemoryGroup::title))
        assertEquals(listOf("mem_2", "mem_1"), groups[0].memories.map { it.id })
        assertEquals(listOf("mem_9", "mem_7"), groups[1].memories.map { it.id })
    }

    @Test
    fun `no memories means no groups`() {
        assertTrue(groupMemoriesByType(emptyList()).isEmpty())
    }

    @Test
    fun `a typed memory defaults to not learned and a rule one carries the flag`() {
        assertFalse(item("mem_1", MemoryType.Explicit).isLearned)
        assertTrue(item("mem_2", MemoryType.Identity, learned = true).isLearned)
    }

    @Test
    fun `stored kinds map to types and an unknown or missing kind reads as a note`() {
        assertEquals(MemoryType.Explicit, MemoryType.fromStoredKind("explicit"))
        assertEquals(MemoryType.Identity, MemoryType.fromStoredKind("identity"))
        assertEquals(MemoryType.Preference, MemoryType.fromStoredKind("preference"))
        assertEquals(MemoryType.Project, MemoryType.fromStoredKind("project"))
        assertEquals(MemoryType.Note, MemoryType.fromStoredKind("note"))
        assertEquals(MemoryType.Note, MemoryType.fromStoredKind("episodic"))
        assertEquals(MemoryType.Note, MemoryType.fromStoredKind(null))
    }

    @Test
    fun `the Source card is only for an imported file, never a memory's own text copy`() {
        val file = SourceProvenance(documentId = "doc_1", filename = "gst.pdf", fileType = FileType.PDF)
        val internalCopy = SourceProvenance(documentId = "doc_2", filename = "Meeting note", fileType = FileType.Text)
        val chat = ChatProvenance(sessionId = "chat_1", messageId = "message_1", excerpt = "remember", dateFormatted = "")

        // An imported document keeps its file.
        assertEquals(file, item("doc_1", null).copy(source = file).importedFileSource)
        // A memory saved from chat, and one typed in directly, both point at the internal copy: hidden.
        assertNull(item("mem_1", MemoryType.Explicit).copy(source = internalCopy, sourceChat = chat).importedFileSource)
        assertNull(item("mem_2", MemoryType.Note).copy(source = internalCopy).importedFileSource)
        // No source at all stays no source.
        assertNull(item("doc_3", null).importedFileSource)
    }

    @Test
    fun `the forget dialog states the count before anything is removed`() {
        assertEquals("Type a word, for example a person, a place or a project.", forgetTopicSummary("", null))
        assertEquals("Counting...", forgetTopicSummary("raj", null))
        assertEquals("No saved memory contains that.", forgetTopicSummary("raj", 0))
        assertEquals("1 memory will be removed.", forgetTopicSummary("raj", 1))
        assertEquals("3 memories will be removed.", forgetTopicSummary("raj", 3))
    }
}
