package app.m0.core.data.repository

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import app.m0.core.data.memory.MemoryRuleExtractor
import app.m0.core.data.memory.MemoryWrite
import app.m0.core.domain.model.Category
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MVP 2.6: a memory saved from a chat message carries that chat and message back to the Memory tab.
 * Runs on a real SQLite database because the link is a three-table LEFT JOIN
 * (`memories` to `messages` to `chats`) and a foreign-key cascade, neither of which a fake can show.
 */
@RunWith(AndroidJUnit4::class)
class ChatProvenanceInstrumentedTest {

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

    private fun insertChat(): Long = db.insertOrThrow("chats", null, ContentValues().apply {
        put("title", "chat")
        put("created_at", SENT_AT)
        put("updated_at", SENT_AT)
    })

    private fun insertUserMessage(chatId: Long, text: String): Long =
        db.insertOrThrow("messages", null, ContentValues().apply {
            put("chat_id", chatId)
            put("role", "user")
            put("text", text)
            put("created_at", SENT_AT)
        })

    private fun saveFromChat(text: String, messageId: Long?) =
        runBlocking { repository.addTypedMemory(text, Category.Notes, messageId) }

    private fun reload(memoryId: String) = runBlocking { repository.getMemoryById(memoryId).first() }

    @Test
    fun aMemorySavedFromAChatMessageCarriesThatChatAndExcerpt() {
        val chatId = insertChat()
        val userText = "remember\nmy wifi password is hunter2 " + "and this is a long tail ".repeat(10)
        val messageId = insertUserMessage(chatId, userText)

        val saved = saveFromChat("my wifi password is hunter2", messageId)

        // The item returned by the save is already complete (this is what the chat's Saved card links to).
        val fromSave = checkNotNull(saved.sourceChat)
        assertEquals("chat_$chatId", fromSave.sessionId)
        assertEquals("message_$messageId", fromSave.messageId)
        assertTrue(fromSave.isChatAvailable)
        assertTrue(fromSave.excerpt.length <= 120)
        assertTrue(fromSave.excerpt.startsWith("remember my wifi password is hunter2"))
        assertFalse("newlines collapse to spaces", fromSave.excerpt.contains('\n'))
        assertTrue(fromSave.excerpt.endsWith("…"))
        assertTrue(fromSave.dateFormatted.isNotBlank())

        // The Memory tab reads it back through the list query and must show the same thing.
        val fromList = runBlocking { repository.getMemories().first() }.single { it.id == saved.id }
        assertEquals(fromSave, fromList.sourceChat)
        assertEquals(fromSave, reload(saved.id)?.sourceChat)
    }

    @Test
    fun aMemoryTypedOutsideAChatHasNoChatProvenance() {
        val saved = saveFromChat("my locker code is 4321", messageId = null)
        assertNull(saved.sourceChat)
        assertNull(reload(saved.id)?.sourceChat)
    }

    @Test
    fun aChatDeletedWithItsMemoriesKeptLeavesTheMemoryButNothingToOpen() {
        val chatId = insertChat()
        val messageId = insertUserMessage(chatId, "remember I like dark mode")
        val saved = saveFromChat("I like dark mode", messageId)
        assertTrue(checkNotNull(saved.sourceChat).isChatAvailable)

        // What LocalChatRepository.deleteSession(keep memories) does: delete the chat; messages cascade
        // and memories.message_id is set to NULL.
        db.delete("chats", "id = ?", arrayOf(chatId.toString()))

        val after = checkNotNull(reload(saved.id))
        assertEquals("the memory itself survives", "I like dark mode", after.rawText)
        val chat = checkNotNull(after.sourceChat)
        assertFalse(chat.isChatAvailable)
        assertNull(chat.sessionId)
        assertNull(chat.messageId)
        assertEquals("", chat.excerpt)
        assertTrue("the memory's own save date is still shown", chat.dateFormatted.isNotBlank())
    }

    @Test
    fun aChatMarkedDeletedKeepsTheExcerptButCannotBeOpened() {
        val chatId = insertChat()
        val messageId = insertUserMessage(chatId, "remember the gate code is 1357")
        val saved = saveFromChat("the gate code is 1357", messageId)
        db.execSQL("UPDATE chats SET deleted_at = ? WHERE id = ?", arrayOf<Any>(SENT_AT + 1, chatId))

        val chat = checkNotNull(checkNotNull(reload(saved.id)).sourceChat)
        assertFalse(chat.isChatAvailable)
        assertEquals("remember the gate code is 1357", chat.excerpt)
        assertEquals("message_$messageId", chat.messageId)
    }

    @Test
    fun aRepeatedFactReturnsTheProvenanceOfTheRowThatAlreadyHoldsIt() {
        val chatId = insertChat()
        val firstMessage = insertUserMessage(chatId, "my name is Raj")
        val secondMessage = insertUserMessage(chatId, "my name is raj")
        val rule = MemoryWrite.rule(requireNotNull(MemoryRuleExtractor.extract("my name is Raj")))

        val first = write("my name is Raj", firstMessage, rule)
        val again = write("my name is raj", secondMessage, rule)

        assertFalse(again.created)
        assertEquals(first.item.id, again.item.id)
        assertEquals("message_$firstMessage", checkNotNull(again.item.sourceChat).messageId)
    }

    private fun write(text: String, messageId: Long, write: MemoryWrite) = db.run {
        beginTransaction()
        try {
            repository.writeMemoryInTransaction(this, text, Category.Notes, messageId, SENT_AT, write)
                .also { setTransactionSuccessful() }
        } finally {
            endTransaction()
        }
    }

    private companion object {
        /** 12 Mar 2026, 10:00 UTC: any fixed instant after 1970 will do. */
        const val SENT_AT = 1_773_309_600_000L
    }
}
