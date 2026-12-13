package app.m0.core.data.repository

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import app.m0.core.data.memory.MemoryOrigin
import app.m0.core.data.memory.MemoryRuleExtractor
import app.m0.core.data.memory.MemoryWrite
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.MemoryType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The SQL side of the typed-memory work: supersession inside the write transaction, the always-on
 * read, use counting and forget-topic. The pure rules are covered by JVM tests; this checks that the
 * rows end up as those rules say, on a real SQLite database.
 */
@RunWith(AndroidJUnit4::class)
class TypedMemoryInstrumentedTest {

    private lateinit var helper: M0DatabaseHelper
    private lateinit var db: SQLiteDatabase
    private lateinit var repository: SqliteMemoryRepository

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(Schema.DB_NAME)
        helper = M0DatabaseHelper(context)
        db = helper.writableDatabase
        repository = SqliteMemoryRepository(helper)
    }

    @After
    fun tearDown() {
        helper.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(Schema.DB_NAME)
    }

    private fun write(text: String, write: MemoryWrite, now: Long = System.currentTimeMillis()) =
        db.run {
            beginTransaction()
            try {
                repository.writeMemoryInTransaction(this, text, Category.Notes, null, now, write).also {
                    setTransactionSuccessful()
                }
            } finally {
                endTransaction()
            }
        }

    private fun rule(text: String) = MemoryWrite.rule(requireNotNull(MemoryRuleExtractor.extract(text)) { text })

    private fun count(sql: String, vararg args: String): Int =
        db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun memoryId(item: app.m0.core.domain.model.MemoryItem) = item.id.removePrefix("mem_").toLong()

    // ---- writes and supersession -----------------------------------------------------------------

    @Test
    fun aRuleWriteStoresTheTypedColumns() {
        val outcome = write("my name is Raj", rule("my name is Raj"))
        assertTrue(outcome.created)
        assertEquals(MemoryType.Identity, outcome.item.memoryType)
        assertTrue(outcome.item.isLearned)
        db.rawQuery(
            "SELECT kind, subject, predicate, object, confidence, origin, is_current FROM memories WHERE id = ?",
            arrayOf(memoryId(outcome.item).toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("identity", c.getString(0))
            assertEquals("user", c.getString(1))
            assertEquals("name", c.getString(2))
            assertEquals("Raj", c.getString(3))
            assertEquals(0.6, c.getDouble(4), 0.0001)
            assertEquals(MemoryOrigin.RULE, c.getString(5))
            assertEquals(1, c.getInt(6))
        }
    }

    @Test
    fun aNewNameSupersedesTheOldOneInTheSameTransaction() {
        val old = write("my name is Raj", rule("my name is Raj")).item
        val new = write("my name is Sam", rule("my name is Sam"))

        assertTrue(new.created)
        assertEquals(1, new.supersededCount)
        db.rawQuery(
            "SELECT is_current, superseded_by, deleted_at FROM memories WHERE id = ?",
            arrayOf(memoryId(old).toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
            assertEquals(memoryId(new.item), c.getLong(1))
            assertTrue("history keeps the row, only the document is hidden", c.isNull(2))
        }
        // The replaced value's document is soft-deleted, so the purge removes its chunk and vector.
        assertEquals(
            1,
            count("SELECT COUNT(*) FROM documents d JOIN memories m ON m.document_id = d.id WHERE m.id = ? AND d.deleted_at IS NOT NULL", memoryId(old).toString())
        )
        assertEquals(1, count("SELECT COUNT(*) FROM memories WHERE is_current = 1 AND predicate = 'name'"))
        val visible = runBlocking { repository.getMemories().first() }
        assertEquals(listOf("my name is Sam"), visible.mapNotNull { it.rawText })
    }

    @Test
    fun undoingANewNameBringsTheOldOneBackSearchable() = runBlocking {
        val old = write("my name is Raj", rule("my name is Raj")).item
        val new = write("my name is Sam", rule("my name is Sam")).item
        // The purge may already have removed the old document's chunk before the reader taps Undo.
        db.execSQL(
            "DELETE FROM chunks WHERE document_id = (SELECT document_id FROM memories WHERE id = ?)",
            arrayOf(memoryId(old))
        )

        repository.undoSavedMemory(new.id)

        assertEquals(1, count("SELECT COUNT(*) FROM memories WHERE id = ? AND is_current = 1 AND superseded_by IS NULL AND deleted_at IS NULL", memoryId(old).toString()))
        assertEquals(1, count("SELECT COUNT(*) FROM memories WHERE id = ? AND deleted_at IS NOT NULL", memoryId(new).toString()))
        // Searchable again: a live document with one chunk holding the old text.
        assertEquals(
            1,
            count(
                "SELECT COUNT(*) FROM memories m JOIN documents d ON d.id = m.document_id JOIN chunks c ON c.document_id = d.id " +
                    "WHERE m.id = ? AND d.deleted_at IS NULL AND c.text = 'my name is Raj'",
                memoryId(old).toString()
            )
        )
        val visible = repository.getMemories().first()
        assertEquals(listOf("my name is Raj"), visible.mapNotNull { it.rawText })
    }

    @Test
    fun deletingANewNameDoesNotBringTheOldOneBack() = runBlocking {
        val old = write("my name is Raj", rule("my name is Raj")).item
        val new = write("my name is Sam", rule("my name is Sam")).item

        repository.deleteMemory(new.id)

        assertEquals(0, count("SELECT COUNT(*) FROM memories WHERE id = ? AND is_current = 1", memoryId(old).toString()))
    }

    @Test
    fun theSameNameAgainWritesNoNewRow() {
        val first = write("my name is Raj", rule("my name is Raj"))
        val again = write("my name is raj", rule("my name is raj"))
        assertFalse(again.created)
        assertEquals(first.item.id, again.item.id)
        assertEquals(1, count("SELECT COUNT(*) FROM memories"))
        assertEquals(1, count("SELECT COUNT(*) FROM documents"))
    }

    @Test
    fun aCommandReplacesTheRuleRowThatSaidTheSameThing() {
        val learned = write("I prefer tea", rule("I prefer tea")).item
        val structured = MemoryRuleExtractor.extract("I prefer tea")
        val command = write("I prefer tea", MemoryWrite.explicit(structured))

        assertTrue(command.created)
        assertEquals(MemoryType.Explicit, command.item.memoryType)
        assertFalse(command.item.isLearned)
        assertEquals(0, count("SELECT is_current FROM memories WHERE id = ?", memoryId(learned).toString()))
        assertEquals(1, count("SELECT COUNT(*) FROM memories WHERE is_current = 1"))
    }

    @Test
    fun severalProjectsAndPreferencesStayCurrentTogether() {
        write("I work on M0", rule("I work on M0"))
        write("I'm building Foo", rule("I'm building Foo"))
        write("I prefer tea", rule("I prefer tea"))
        write("I prefer short answers", rule("I prefer short answers"))
        assertEquals(4, count("SELECT COUNT(*) FROM memories WHERE is_current = 1"))
    }

    @Test
    fun aPlainNoteIsNeverDeduplicatedOrSuperseded() {
        write("wifi pass is 1", MemoryWrite.NOTE)
        write("wifi pass is 1", MemoryWrite.NOTE)
        assertEquals(2, count("SELECT COUNT(*) FROM memories WHERE is_current = 1 AND kind = 'note'"))
    }

    // ---- always-on read ------------------------------------------------------------------------

    @Test
    fun theAlwaysOnLayerReadsCurrentPinnedExplicitNoteIdentityAndPreferenceOnly() {
        val now = 1_000L
        write("remember I like dark mode", MemoryWrite.explicit(), now + 1)
        write("my wifi note", MemoryWrite.NOTE, now + 2)
        write("my name is Raj", rule("my name is Raj"), now + 3)
        write("I prefer tea", rule("I prefer tea"), now + 4)
        write("I work on M0", rule("I work on M0"), now + 5)
        val pinnedProject = write("I'm building Foo", rule("I'm building Foo"), now + 6).item
        db.execSQL("UPDATE memories SET pinned = 1 WHERE id = ?", arrayOf(memoryId(pinnedProject)))
        write("my name is Sam", rule("my name is Sam"), now + 7) // replaces Raj
        val deleted = write("remember secret", MemoryWrite.explicit(), now + 8).item
        runBlocking { repository.deleteMemory(deleted.id) }

        val block = repository.loadAlwaysOn(contextTokens = 4096)
        val text = requireNotNull(block.text)
        assertTrue(text.contains("I'm building Foo")) // pinned, whatever its kind
        assertTrue(text.contains("my name is Sam"))
        assertTrue(text.contains("I prefer tea"))
        assertTrue(text.contains("I like dark mode"))
        assertTrue(text.contains("my wifi note"))
        assertFalse("an unpinned project is not always-on", text.contains("I work on M0"))
        assertFalse("a replaced value is history", text.contains("my name is Raj"))
        assertFalse("a deleted memory is gone", text.contains("secret"))
        // pinned first, then explicit/note (newest first), then identity, then preference
        assertTrue(text.indexOf("I'm building Foo") < text.indexOf("my wifi note"))
        assertTrue(text.indexOf("my wifi note") < text.indexOf("I like dark mode"))
        assertTrue(text.indexOf("I like dark mode") < text.indexOf("my name is Sam"))
        assertTrue(text.indexOf("my name is Sam") < text.indexOf("I prefer tea"))
    }

    @Test
    fun aSmallContextBudgetDropsFromTheBottom() {
        val now = 1_000L
        write("remember always answer in Hinglish", MemoryWrite.explicit(), now)
        repeat(40) { write("I prefer item number $it", rule("I prefer item number $it"), now + 1 + it) }

        val block = repository.loadAlwaysOn(contextTokens = 512) // 128 tokens
        assertEquals(1L, block.memoryIds.first())
        assertTrue(block.memoryIds.size < 41)
        assertNotNull(block.text)
    }

    @Test
    fun noMemoriesMeansNoBlock() {
        assertNull(repository.loadAlwaysOn(contextTokens = 2048).text)
    }

    @Test
    fun usingMemoriesCountsOneUseEach() {
        val a = write("remember a", MemoryWrite.explicit()).item
        val b = write("remember b", MemoryWrite.explicit()).item
        repository.recordMemoryUse(listOf(memoryId(a)), now = 5_000L)
        repository.recordMemoryUse(listOf(memoryId(a), memoryId(b)), now = 6_000L)
        db.rawQuery("SELECT use_count, last_used_at FROM memories WHERE id = ?", arrayOf(memoryId(a).toString())).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2, c.getInt(0))
            assertEquals(6_000L, c.getLong(1))
        }
        db.rawQuery("SELECT use_count FROM memories WHERE id = ?", arrayOf(memoryId(b).toString())).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        repository.recordMemoryUse(emptyList()) // nothing to do, nothing thrown
    }

    // ---- forget topic ------------------------------------------------------------------------------

    @Test
    fun forgettingATopicRemovesCurrentAndHistoryRowsThatMentionIt() = runBlocking {
        write("my name is Raj", rule("my name is Raj"))
        write("my name is Sam", rule("my name is Sam")) // Raj is now history
        write("I prefer tea", rule("I prefer tea"))
        write("I work on M0", rule("I work on M0"))
        write("remember Raj owes me money", MemoryWrite.explicit())

        assertEquals(1, repository.countMemoriesAbout("raj")) // only the current row counts
        var purgeScheduled = 0
        repository.onContentSoftDeleted = { purgeScheduled++ }
        assertEquals(1, repository.forgetTopic("raj"))
        assertEquals(1, purgeScheduled)

        assertEquals(0, count("SELECT COUNT(*) FROM memories WHERE deleted_at IS NULL AND text LIKE '%Raj%'"))
        assertEquals(3, count("SELECT COUNT(*) FROM memories WHERE deleted_at IS NULL"))
        assertEquals(0, repository.countMemoriesAbout("raj"))
        val visible = repository.getMemories().first().mapNotNull { it.rawText }.toSet()
        assertEquals(setOf("my name is Sam", "I prefer tea", "I work on M0"), visible)
    }

    @Test
    fun forgettingATopicSoftDeletesTheDocumentsSoThePurgeRemovesVectors() = runBlocking {
        val item = write("remember Rohan likes cricket", MemoryWrite.explicit()).item
        val documentId = count(
            "SELECT document_id FROM memories WHERE id = ?", memoryId(item).toString()
        ).toLong()
        assertTrue(documentId > 0)
        assertEquals(1, repository.forgetTopic("cricket"))
        assertEquals(
            1,
            count("SELECT COUNT(*) FROM documents WHERE id = ? AND deleted_at IS NOT NULL", documentId.toString())
        )
    }

    @Test
    fun forgettingNothingTouchesNothing() = runBlocking {
        write("I prefer tea", rule("I prefer tea"))
        var purgeScheduled = 0
        repository.onContentSoftDeleted = { purgeScheduled++ }
        assertEquals(0, repository.forgetTopic("coffee"))
        assertEquals(0, repository.forgetTopic("   "))
        assertEquals(0, repository.forgetTopic("the"))
        assertEquals(0, purgeScheduled)
        assertEquals(1, count("SELECT COUNT(*) FROM memories WHERE deleted_at IS NULL"))
    }

    @Test
    fun theGenericUserSubjectNeverMatchesATopic() = runBlocking {
        write("my name is Raj", rule("my name is Raj"))
        write("I prefer tea", rule("I prefer tea"))
        assertEquals(0, repository.countMemoriesAbout("user"))
        assertEquals(0, repository.forgetTopic("user"))
    }
}
