package app.m0.data

import android.content.ContentValues
import android.os.SystemClock
import app.m0.intelligence.engine.LabelledValues
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.memory.AlwaysOnBlock
import app.m0.core.data.memory.MemoryCapture
import app.m0.core.data.memory.MemoryRuleExtractor
import app.m0.core.data.memory.MemoryWrite
import app.m0.core.data.memory.RuleMemory
import app.m0.core.data.repository.ImportStatusNotifier
import app.m0.core.data.repository.ImportStatusRules
import app.m0.core.data.repository.SqliteMemoryRepository
import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ChatHistoryGroup
import app.m0.core.domain.model.ChatMessage
import app.m0.core.domain.model.ChatSession
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryType
import app.m0.core.domain.model.SourceProvenance
import app.m0.core.domain.model.SupersededValue
import app.m0.core.domain.repository.ChatRepository
import app.m0.core.domain.repository.MemoryRepository
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.engine.RetrievalPipeline
import app.m0.intelligence.inference.ConversationTurn
import app.m0.intelligence.safety.HallucinationDetector
import app.m0.intelligence.inference.Generator
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Chat persistence and response mapping for the app process.
 *
 * Exact values always originate from [RetrievalPipeline], which filters the database to
 * checksum-validated entities. This repository deliberately contains no demo values.
 */
import app.m0.core.data.identity.IdentityManager
import app.m0.core.data.identity.LiveDataDetector

class LocalChatRepository(
    private val dbHelper: M0DatabaseHelper,
    private val memoryRepository: MemoryRepository,
    private val retrievalPipeline: RetrievalPipeline,
    private val identityManager: IdentityManager? = null,
    private val activeGenerator: () -> Generator? = { null },
    private val runtimeConfig: () -> RuntimeConfig = { RuntimeConfig.LEGACY_DEFAULT },
    /** The "Learn from chats" setting, read for every message. Off stops rule and sentence-shape saves, never "remember ...". */
    private val learnFromChats: () -> Boolean = { true },
    /**
     * Brackets every generation so a process killed mid-answer is attributed to the model shape
     * that was running (AdaptiveRuntime poison ledger). Called on the IO dispatcher.
     */
    private val onGenerationStarted: () -> Unit = {},
    private val onGenerationFinished: () -> Unit = {},
    /**
     * Brackets the whole answer (search, generation, save) so it keeps running when the reader
     * leaves M0. Called on the caller's thread right when the reader sends, while M0 is still in
     * the foreground; Android 12+ refuses a foreground service started later from the background.
     */
    private val onAnswerStarted: () -> Unit = {},
    private val onAnswerFinished: () -> Unit = {},
    /** Why answers are document-only right now, or null. M0Application maps the runtime mode onto it. */
    override val runtimeNotice: StateFlow<String?> = MutableStateFlow(null)
) : ChatRepository {

    private val refreshSignal = MutableStateFlow(0L)
    private val transactionalMemoryRepository = memoryRepository as? SqliteMemoryRepository
    private val _streamingAnswer = MutableStateFlow<String?>(null)
    override val streamingAnswer: StateFlow<String?> = _streamingAnswer.asStateFlow()

    override fun getMessages(sessionId: String): Flow<List<ChatMessage>> = refreshSignal.map {
        val chatId = chatIdFor(sessionId) ?: return@map emptyList()
        ensureChat(chatId)
        queryMessages(chatId)
    }.flowOn(Dispatchers.IO)

    override fun getSessions(): Flow<List<ChatSession>> = refreshSignal.map {
        ensureChat(DEFAULT_CHAT_ID)
        val db = dbHelper.readableDatabase
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        db.rawQuery(
            """
            SELECT c.id, c.title, c.updated_at,
                   (SELECT text FROM messages m WHERE m.chat_id = c.id AND m.role = 'user'
                    ORDER BY m.created_at DESC LIMIT 1),
                   (SELECT COUNT(*) FROM memories mm
                    JOIN messages m ON m.id = mm.message_id WHERE m.chat_id = c.id AND mm.deleted_at IS NULL AND mm.is_current = 1)
            FROM chats c
            WHERE c.deleted_at IS NULL
            ORDER BY c.updated_at DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val updatedAt = cursor.getLong(2)
                    add(
                        ChatSession(
                            id = "chat_${cursor.getLong(0)}",
                            title = cursor.getString(1).orEmpty().ifBlank { "New chat" },
                            snippet = cursor.getString(3).orEmpty(),
                            timestampFormatted = formatChatTimestamp(updatedAt, now, zone),
                            group = chatHistoryGroupFor(updatedAt, now, zone),
                            memoryCountPreserved = cursor.getInt(4)
                        )
                    )
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun sendMessage(sessionId: String, text: String): ChatMessage {
        onAnswerStarted()
        try {
            return answerMessage(sessionId, text)
        } finally {
            onAnswerFinished()
        }
    }

    private suspend fun answerMessage(sessionId: String, text: String): ChatMessage = withContext(Dispatchers.IO) {
        val chatId = chatIdFor(sessionId) ?: DEFAULT_CHAT_ID
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase

        val generator = activeGenerator()
        val assistantName = identityManager?.identity?.value?.assistantName ?: "MyMemo"
        val isGibberishInput = isGibberish(text)
        val capture = if (isGibberishInput) {
            MemoryCapture.None
        } else {
            MemoryCapture.decide(text, learnFromChats(), ::rememberCommand, ::extractSentenceShapeFact)
        }
        val rememberedText = when (capture) {
            is MemoryCapture.Explicit -> capture.payload
            is MemoryCapture.SentenceShape -> capture.sentence
            else -> null
        }
        val conversational = if (isGibberishInput) null else conversationalReply(text)
        val liveTopics = if (isGibberishInput) emptyList() else LiveDataDetector.detect(text)

        // 1. Insert user message immediately in a quick transaction so UI renders user bubble without blocking
        val userMessageId: Long
        db.beginTransaction()
        try {
            ensureChat(db, chatId)
            userMessageId = db.insertOrThrow("messages", null, ContentValues().apply {
                put("chat_id", chatId)
                put("role", "user")
                put("text", text)
                put("created_at", now)
            })
            db.update("chats", ContentValues().apply {
                put("title", text.take(72))
                put("updated_at", now)
            }, "id = ?", arrayOf(chatId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshSignal.value = now
        // A fact a rule found ("my name is ...") is saved quietly, before the answer is built so the
        // always-on layer already holds it for this very turn. It never produces a Saved card; the
        // reply is a plain line that says where it went. Null when nothing was saved.
        val learnedType: MemoryType? =
            if (capture is MemoryCapture.Learned) saveLearnedFact(capture.fact, userMessageId, now) else null
        // From here the screen shows a live "thinking" bubble instead of a frozen list.
        _streamingAnswer.value = ""
        val history = recentTurns(chatId, userMessageId)

        // 2. Compute response OUTSIDE the transaction (avoids holding SQLite locks during inference/retrieval)
        var memoryChanged = false
        var supersededByThisTurn = false
        // Two kinds of question are answered without the model, from the database or the saved memory
        // alone: questions about the files themselves ("how many PDFs", "latest bill") and "what is my
        // name". Looked at only when no branch below that comes first (a memory save, a greeting)
        // will answer, and never allowed to fail the message.
        val answersLocally = rememberedText == null && capture !is MemoryCapture.Learned && !isGibberishInput &&
            conversational == null && !LiveDataDetector.isOnlyLiveData(text, liveTopics)
        val fileAnswer: AnswerPayload? = if (answersLocally) {
            runCatching { FileQuestions.answer(db, text, now, ZoneId.systemDefault(), Locale.getDefault()) }.getOrNull()
        } else {
            null
        }
        val nameState: StatedName? = if (answersLocally && fileAnswer == null && LabelledValues.asksForOwnName(text)) {
            // Unreadable memory is "unclear", not "nothing told": a file's name must not stand in for it.
            runCatching { StatedNames.resolve(db, identityManager?.identity?.value?.userName) }.getOrDefault(StatedName.Unclear)
        } else {
            null
        }
        val payload: AnswerPayload = try {
            when {
            rememberedText != null -> {
                val writer = transactionalMemoryRepository
                if (writer == null) {
                    AnswerPayload.Error("$assistantName couldn't save that memory locally. Please try again.")
                } else {
                    // A "remember ..." command is an explicit memory; when its text is also a known
                    // shape ("remember my name is Ravi") the typed columns are filled so a later
                    // "my name is Sam" replaces it. The sentence-shape save keeps the sentence as a
                    // note, labelled as learned.
                    val write = when (capture) {
                        is MemoryCapture.Explicit -> MemoryWrite.explicit(MemoryRuleExtractor.extract(capture.payload))
                        else -> MemoryWrite.SENTENCE_SHAPE
                    }
                    db.beginTransaction()
                    try {
                        val outcome = writer.writeMemoryInTransaction(db, rememberedText, Category.Notes, userMessageId, now, write)
                        val memory = outcome.item
                        db.setTransactionSuccessful()
                        memoryChanged = outcome.created
                        supersededByThisTurn = outcome.supersededCount > 0
                        AnswerPayload.SavedMemory(
                            memoryId = memory.id,
                            title = memory.title,
                            category = memory.category,
                            snippet = memory.rawText.orEmpty(),
                            isUndone = false
                        )
                    } catch (_: Exception) {
                        AnswerPayload.Error("$assistantName couldn't save that memory locally. Please try again.")
                    } finally {
                        db.endTransaction()
                    }
                }
            }
            // The statement was just learned. Without this branch a "my ..." sentence falls into the
            // personal-query branch below and is answered "I couldn't find any note ...", right after
            // M0 stored it.
            capture is MemoryCapture.Learned && learnedType != null -> {
                AnswerPayload.Conversation(
                    "Got it, I picked that up: \"${capture.fact.text}\". " +
                        "It's under ${learnedType.heading} in Memory, where you can edit or delete it."
                )
            }
            isGibberishInput -> {
                AnswerPayload.Conversation("I didn't quite catch that. Could you please rephrase or let me know what you'd like help with?")
            }
            // A greeting, a courtesy or a "who are you" already has an exact local answer. Asking
            // the local model to rephrase it costs a full prompt prefill plus decode — measured at
            // 49 s for "hi" on the emulator — and cannot beat the answer already in hand.
            conversational != null -> {
                AnswerPayload.Conversation(conversational)
            }
            // Asked only for something this phone cannot know. The honest answer is already
            // written, and no amount of model time can improve on it.
            LiveDataDetector.isOnlyLiveData(text, liveTopics) -> {
                AnswerPayload.Conversation(
                    LiveDataDetector.refusalSentence(liveTopics, assistantName)
                )
            }
            // "How many PDFs do I have", "latest bill": counted or listed from the file table.
            fileAnswer != null -> fileAnswer
            // "What is my name" when the user told M0 their name: that answer, not a name in a file.
            nameState is StatedName.Stated -> AnswerPayload.Conversation("Your name is ${nameState.name}.")
            else -> {
                val isPersonalQuery = isPersonalMemoryQuery(text)
                val searchStarted = SystemClock.elapsedRealtime()
                val outcome = runCatching { retrievalPipeline.processQuery(text) }.getOrNull()
                val searched = SystemClock.elapsedRealtime()
                val isOutcomeRelevant = outcome is AnswerOutcome.Found &&
                        (outcome.confidence >= 0.9 || isMatchRelevantToQuery(text, outcome.value))
                // A checksum-validated identifier keeps its exact-value card. Anything else is
                // answered from the best passages across all files, when a model is available.
                val exactOutcome = outcome?.takeIf { it.isExactIdentifierAnswer() }
                // Passages are fetched even without a model: a labelled value ("Roll No: ...") is
                // answered from them by copying, which needs no model and is most useful when
                // memory is too low to load one.
                val retrieved =
                    if (exactOutcome == null) topPassagesFor(text) else RetrievalPipeline.Passages.EMPTY
                // The copy step looks in every passage found; the model is sent only the ones worth
                // its reading time (see AdaptivePassages).
                val chunks = retrieved.pool
                val passagesFound = SystemClock.elapsedRealtime()
                val labelled = labelledValueFor(text, chunks, ownNameStated = nameState != null)
                val modelReadsPassages = labelled == null && generator != null && chunks.isNotEmpty()
                // The reranker costs 1.2 to 2.0 s per question on the phone and only changes which
                // passages the model reads. A value copied out of the pool above never reaches the
                // model, so the reranker runs here, after that copy found nothing, not before it.
                val passages =
                    if (modelReadsPassages) rerankedPassagesFor(text, retrieved) else retrieved
                val grounded = if (modelReadsPassages && generator != null) {
                    groundedAnswer(generator, text, passages.forPrompt, history, liveTopics)
                } else {
                    null
                }
                // Stage times and counts only; the question and the passages are never logged.
                android.util.Log.i(
                    "LocalChatRepository",
                    "timing: search=${searched - searchStarted}ms passages=${passagesFound - searched}ms " +
                        "(n=${chunks.size} sent=${passages.forPrompt.size}) " +
                        "grounded=${SystemClock.elapsedRealtime() - passagesFound}ms"
                )
                // The model was asked and produced nothing usable. Asking it again with no sources
                // would only repeat the failure, so the answer falls back to what retrieval found.
                val generationFailed = generator != null && labelled == null && chunks.isNotEmpty() && grounded == null
                // Almost any question finds some weak passage. When the model says the passages do
                // not cover it and the reader did not ask about their own records ("capital of
                // France?"), it is answered from the model's own knowledge below, not as a
                // "not in your files" card.
                val groundedToShow = grounded?.takeUnless { !it.foundInFiles && !isPersonalQuery }
                // The model already read these passages and found nothing; an excerpt card of the
                // same weak match would contradict it.
                val passagesRejected = grounded?.foundInFiles == false

                when {
                    exactOutcome != null -> exactOutcome.toPayload(text)
                    labelled != null -> labelled.toPayload(text)
                    groundedToShow != null -> groundedToShow
                    isOutcomeRelevant && !passagesRejected -> (outcome as AnswerOutcome.Found).toPayload(text)
                    outcome is AnswerOutcome.Ambiguous && !passagesRejected -> {
                        outcome.toPayload(text)
                    }
                    isPersonalQuery -> {
                        // User specifically asked about personal memory/credential/note, but it was not found
                        AnswerPayload.Conversation(
                            "I couldn't find any note or document matching \"$text\" in your local memory. You can tell me to remember it whenever you'd like!"
                        )
                    }
                    generationFailed -> AnswerOutcome.NotFound().toPayload(text)
                    generator != null -> {
                        // A message that mixes an impossible request with a real one is split: the
                        // impossible half is answered here, in words the app is certain of, and the
                        // model is only shown the half it can actually do.
                        val answerable = if (liveTopics.isEmpty()) {
                            text
                        } else {
                            LiveDataDetector.answerableRemainder(text) ?: text
                        }
                        val preface = if (liveTopics.isEmpty()) {
                            ""
                        } else {
                            LiveDataDetector.refusalSentence(liveTopics, assistantName) + "\n\n"
                        }
                        if (preface.isNotEmpty()) _streamingAnswer.value = preface
                        // Once the impossible clause has been removed from the question, telling the
                        // model about it as well makes it repeat the refusal the app already wrote.
                        // The instruction is only a backstop for a message that could not be split.
                        val promptTopics = if (answerable == text) liveTopics else emptyList()
                        val memory = alwaysOnMemory()
                        val generated = streamAnswer(
                            generator = generator,
                            question = answerable,
                            groundingFacts = emptyList(),
                            systemPrompt = identityManager?.buildSystemPrompt(
                                liveDataTopics = promptTopics,
                                memoryBlock = memory.text
                            ),
                            history = history,
                            preface = preface,
                            injectedMemoryIds = memory.memoryIds
                        )

                        if (generated != null) {
                            AnswerPayload.Conversation(generated)
                        } else {
                            AnswerPayload.Conversation("I'm here to help! Could you please rephrase or let me know what you need?")
                        }
                    }
                    else -> {
                        AnswerPayload.Conversation(
                            "I couldn't find anything matching that in your local memory. You can load a local AI model in Settings to chat freely about any topic!"
                        )
                    }
                }
            }
            }
        } catch (cancelled: CancellationException) {
            // Without this the screen would keep showing "thinking" forever after Stop.
            _streamingAnswer.value = null
            throw cancelled
        } catch (failure: Exception) {
            // A failure is an answer too: it is stored as an error card with Retry. The question
            // text is not logged, only the exception.
            android.util.Log.e("LocalChatRepository", "Answering failed", failure)
            AnswerPayload.Error()
        } catch (fatal: Throwable) {
            _streamingAnswer.value = null
            throw fatal
        }

        // 3. Insert assistant message in a quick transaction. Stopping an answer half-way is a
        // normal action, so the text produced so far is still written rather than thrown away.
        var assistantMessageId = -1L
        val assistantTimestamp = System.currentTimeMillis()
        withContext(NonCancellable) {
            db.beginTransaction()
            try {
                assistantMessageId = db.insertOrThrow("messages", null, ContentValues().apply {
                    put("chat_id", chatId)
                    put("role", "assistant")
                    put("answer_json", payload.toJson().toString())
                    // Question to stored answer, wall clock: the number a speed change is judged by.
                    put("latency_ms", assistantTimestamp - now)
                    put("route", payload::class.simpleName?.lowercase())
                    put("created_at", assistantTimestamp)
                })
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            if (memoryChanged) {
                transactionalMemoryRepository?.notifyChanged(now)
                // A saved note is a new document with no vector, exactly like an imported file.
                // Without this signal the semantic index was only ever rebuilt when a file was
                // imported, so everything the user typed at the assistant stayed unsearchable by
                // meaning — measured on 2026-09-04 as 1 chunk and 0 rows in vector_meta.
                ImportStatusNotifier.notifyChanged()
            }
            // The value this save replaced has a soft-deleted document; let the purge take its chunk and vector.
            if (supersededByThisTurn) transactionalMemoryRepository?.onContentSoftDeleted?.invoke()
            // Publish the stored message before dropping the live bubble, so the text never blinks.
            refreshSignal.value = assistantTimestamp
            _streamingAnswer.value = null
        }

        return@withContext ChatMessage(
            id = "message_$assistantMessageId",
            sessionId = "chat_$chatId",
            isUser = false,
            timestampFormatted = "Just now",
            answerPayload = payload
        )
    }

    override suspend fun rememberFromChat(sessionId: String, text: String): MemoryItem = withContext(Dispatchers.IO) {
        val chatId = chatIdFor(sessionId) ?: DEFAULT_CHAT_ID
        ensureChat(chatId)
        val sourceMessageId = latestUserMessageId(chatId)
        val memory = memoryRepository.addTypedMemory(text, Category.Notes, sourceMessageId)
        refreshSignal.value = System.currentTimeMillis()
        memory
    }

    override suspend fun undoRemember(memoryId: String) = withContext(Dispatchers.IO) {
        memoryRepository.undoSavedMemory(memoryId)
        patchSavedMemoryCards(memoryId) { it.copy(isUndone = true) }
        transactionalMemoryRepository?.notifyChanged(System.currentTimeMillis())
        refreshSignal.value = System.currentTimeMillis()
    }

    override suspend fun findMemory(memoryId: String): MemoryItem? = withContext(Dispatchers.IO) {
        val memory = memoryRepository.getMemoryById(memoryId).first() ?: return@withContext null
        // A typed memory's title is a shortened first line. The editor must open on the whole text,
        // otherwise saving would overwrite the memory with its own abbreviation.
        memory.copy(title = memory.rawText?.takeIf(String::isNotBlank) ?: memory.title)
    }

    override suspend fun updateMemory(
        memoryId: String,
        text: String,
        category: Category,
        isPinned: Boolean
    ) = withContext(Dispatchers.IO) {
        memoryRepository.updateMemory(memoryId, text, category, isPinned)
        // Show the edit on the chat card that announced the save.
        val saved = memoryRepository.getMemoryById(memoryId).first() ?: return@withContext
        patchSavedMemoryCards(memoryId) {
            it.copy(title = saved.title, category = saved.category, snippet = saved.rawText.orEmpty())
        }
        refreshSignal.value = System.currentTimeMillis()
    }

    /** Rewrites every stored "saved to memory" card for [memoryId]. */
    private fun patchSavedMemoryCards(
        memoryId: String,
        patch: (AnswerPayload.SavedMemory) -> AnswerPayload.SavedMemory
    ) {
        val db = dbHelper.writableDatabase
        db.rawQuery(
            "SELECT id, answer_json FROM messages WHERE role = 'assistant' AND answer_json LIKE ?",
            arrayOf("%\"id\":\"$memoryId\"%")
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val msgId = cursor.getLong(0)
                val payload = cursor.getString(1)?.toPayloadOrNull()
                if (payload is AnswerPayload.SavedMemory && payload.memoryId == memoryId) {
                    db.update(
                        "messages",
                        ContentValues().apply { put("answer_json", patch(payload).toJson().toString()) },
                        "id = ?",
                        arrayOf(msgId.toString())
                    )
                }
            }
        }
    }

    override suspend fun deleteSession(sessionId: String, deletePreservedMemories: Boolean) = withContext(Dispatchers.IO) {
        val chatId = chatIdFor(sessionId) ?: return@withContext
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            if (deletePreservedMemories) {
                db.execSQL(
                    """
                    UPDATE documents SET deleted_at = ?
                    WHERE id IN (
                        SELECT document_id FROM memories
                        WHERE message_id IN (SELECT id FROM messages WHERE chat_id = ?)
                          AND document_id IS NOT NULL
                    ) AND deleted_at IS NULL
                    """.trimIndent(),
                    arrayOf(now, chatId)
                )
                db.execSQL(
                    "UPDATE memories SET deleted_at = ? WHERE message_id IN (SELECT id FROM messages WHERE chat_id = ?)",
                    arrayOf(now, chatId)
                )
            }
            db.delete("chats", "id = ?", arrayOf(chatId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        transactionalMemoryRepository?.notifyChanged(now)
        if (deletePreservedMemories) transactionalMemoryRepository?.onContentSoftDeleted?.invoke()
        refreshSignal.value = now
    }

    override suspend fun createNewSession(): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        // An existing chat with no messages is reused, so repeated "New chat" taps cannot fill
        // the history with empty entries.
        val emptyChatId = db.rawQuery(
            """
            SELECT c.id FROM chats c
            WHERE c.deleted_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat_id = c.id)
            ORDER BY c.updated_at DESC
            LIMIT 1
            """.trimIndent(),
            null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        if (emptyChatId != null) {
            db.execSQL("UPDATE chats SET updated_at = ? WHERE id = ?", arrayOf(now, emptyChatId))
            refreshSignal.value = System.currentTimeMillis()
            return@withContext "chat_$emptyChatId"
        }
        val id = db.insert("chats", null, ContentValues().apply {
            put("title", "New chat")
            put("created_at", now)
            put("updated_at", now)
            put("pinned", 0)
        })
        refreshSignal.value = System.currentTimeMillis()
        "chat_$id"
    }

    /**
     * Collects a local answer piece by piece, publishing each one so the chat screen can draw the
     * text as it arrives. A stopped answer keeps whatever was written before the stop.
     */
    private suspend fun streamAnswer(
        generator: Generator,
        question: String,
        groundingFacts: List<String>,
        systemPrompt: String?,
        history: List<ConversationTurn>,
        /** Text the app is certain of, shown before the model's own words and kept in the answer. */
        preface: String = "",
        /** The always-on memories this prompt carries; each is counted as used once the answer is done. */
        injectedMemoryIds: List<Long> = emptyList(),
        /** Grounded answers: keeps the NOT_IN_FILES sentinel out of the live bubble, which then stays on "thinking". */
        hideSentinel: Boolean = false
    ): String? {
        val generatedText = StringBuilder()
        // Decision 4.3: the model never produces an identifier. Only what the model was given counts
        // as grounding; earlier assistant turns are excluded so an old invention cannot vouch for itself.
        val grounding = buildString {
            append(question).append('\n')
            groundingFacts.forEach { append(it).append('\n') }
            systemPrompt?.let { append(it).append('\n') }
            history.filter { it.role == ConversationTurn.ROLE_USER }.forEach { append(it.text).append('\n') }
        }
        val answer = StringBuilder(preface)
        fun shown(complete: Boolean = true) =
            preface + HallucinationDetector.redactUngroundedIdentifiers(
                generatedText.toString(), grounding, complete,
                // Amounts are judged only in an answer from the user's files. A general question
                // ("15% of 2000") has no passages, and its computed amount is not about their data.
                checkAmounts = groundingFacts.isNotEmpty()
            )
        withContext(Dispatchers.IO) { onGenerationStarted() }
        try {
            generator.generateAnswerStream(
                question = question,
                groundingFacts = groundingFacts,
                systemPromptOverride = systemPrompt,
                history = history
            ).collect { piece ->
                generatedText.append(piece)
                _streamingAnswer.value =
                    if (hideSentinel && GroundedText.hidesWhileStreaming(generatedText.toString())) preface else shown(complete = false)
            }
        } catch (_: CancellationException) {
            // The reader pressed Stop. Keep the partial answer instead of discarding it.
        } catch (error: Exception) {
            android.util.Log.e("LocalChatRepository", "Local generation failed (question length ${question.length})", error)
            return null
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                onGenerationFinished()
                // After the turn, off the main thread, best effort (recordMemoryUse swallows failures).
                transactionalMemoryRepository?.recordMemoryUse(injectedMemoryIds)
            }
        }
        answer.setLength(0)
        answer.append(shown())
        val whole = answer.toString().trim()
        // The preface alone is a complete, honest answer even if the model produced nothing.
        if (whole == preface.trim()) return whole.takeIf(String::isNotEmpty)
        return whole.takeIf { it.isNotEmpty() && !isSystemAcknowledgment(it.removePrefix(preface).trim()) }
    }

    /**
     * The always-on memory layer for this turn: pinned memories plus every current explicit, note,
     * identity and preference memory, packed under 25% of the model's context. A failed read means
     * the answer goes out without it rather than not at all.
     */
    private fun alwaysOnMemory(): AlwaysOnBlock =
        runCatching { transactionalMemoryRepository?.loadAlwaysOn(runtimeConfig().contextTokens) }
            .getOrNull() ?: AlwaysOnBlock.EMPTY

    /**
     * The last few turns of this chat, so a follow-up question is answered in context. How many is
     * a device decision: every turn is re-read into the prompt, so history is what makes later
     * messages slower than earlier ones on a small phone.
     */
    private fun recentTurns(chatId: Long, excludeMessageId: Long): List<ConversationTurn> =
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT role, text, answer_json FROM messages
            WHERE chat_id = ? AND id != ?
            ORDER BY created_at DESC, id DESC
            LIMIT ${runtimeConfig().historyTurns * 2}
            """.trimIndent(),
            arrayOf(chatId.toString(), excludeMessageId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val isUser = cursor.getString(0) == "user"
                    val body = if (isUser) {
                        cursor.getString(1).orEmpty()
                    } else {
                        cursor.getString(2)?.toPayloadOrNull()?.spokenText().orEmpty()
                    }
                    if (body.isNotBlank()) {
                        add(
                            ConversationTurn(
                                role = if (isUser) ConversationTurn.ROLE_USER else ConversationTurn.ROLE_ASSISTANT,
                                text = body
                            )
                        )
                    }
                }
            }.reversed().dropWhile { it.role != ConversationTurn.ROLE_USER }
                // Chat templates require strict user/assistant alternation. The window can start or
                // end mid-pair, and either edge makes the template reject the whole conversation.
                .dropLastWhile { it.role != ConversationTurn.ROLE_ASSISTANT }
        }

    /** The part of a stored answer that reads back as something the assistant said. */
    private fun AnswerPayload.spokenText(): String? = when (this) {
        is AnswerPayload.Conversation -> message
        is AnswerPayload.Found -> value
        is AnswerPayload.Ambiguous -> primaryValue
        is AnswerPayload.SavedMemory -> "Saved: $title"
        is AnswerPayload.Grounded -> answer
        else -> null
    }

    /**
     * True for an answer that came from checksum-validated entity rows (a PAN, an account number, a
     * file that holds one) and not from a text search. Those keep their exact-value card and are
     * never rewritten by a model.
     */
    private fun AnswerOutcome.isExactIdentifierAnswer(): Boolean = when (this) {
        is AnswerOutcome.Found -> confidence >= 0.9 && !isTextSearchResult()
        is AnswerOutcome.Ambiguous -> candidates.firstOrNull()?.isTextSearchResult() == false
        is AnswerOutcome.NotFound -> false
    }

    /** The vague route labels its excerpt "MATCHING MEMORY"; the topic lookup labels it "DOCUMENT: <name>". */
    private fun AnswerOutcome.Found.isTextSearchResult(): Boolean =
        label == "MATCHING MEMORY" || label.orEmpty().startsWith("DOCUMENT:")

    /** The passages the answer is written from; empty when retrieval fails, so the chat still answers. */
    private suspend fun topChunksFor(
        question: String,
        limit: Int = runtimeConfig().maxGroundingFacts
    ): List<RankedChunk> = topPassagesFor(question, limit).pool

    /**
     * [topChunksFor] plus the part of them the model should read ([RetrievalPipeline.Passages.forPrompt]).
     * The reranker is not run here: [rerankedPassagesFor] does it once the model is known to read them.
     */
    private suspend fun topPassagesFor(
        question: String,
        limit: Int = runtimeConfig().maxGroundingFacts
    ): RetrievalPipeline.Passages = try {
        retrievalPipeline.retrievePassages(question, limit, rerank = false)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        android.util.Log.w("LocalChatRepository", "Retrieving passages failed", failure)
        RetrievalPipeline.Passages.EMPTY
    }

    /** [passages] with the reranker applied to what the model reads; unchanged when it cannot run. */
    private suspend fun rerankedPassagesFor(
        question: String,
        passages: RetrievalPipeline.Passages
    ): RetrievalPipeline.Passages = try {
        retrievalPipeline.rerankForPrompt(question, passages)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        android.util.Log.w("LocalChatRepository", "Reranking passages failed", failure)
        passages
    }

    /**
     * The labelled value [LabelledValues] copies for [question], or null. The passages the model would
     * be given come first. A name / parents' name / date-of-birth question that finds nothing in them
     * (a Hinglish question shares no words with "Father's Name") is searched once more with the
     * label's own English words and a wider net, and only this copy step sees the extra passages, so
     * the model's prompt does not grow.
     */
    private suspend fun labelledValueFor(question: String, chunks: List<RankedChunk>, ownNameStated: Boolean): AnswerOutcome? {
        val first = LabelledValues.find(question, chunks, ownNameStated)
        // NotFound ("that semester is not printed in these passages") may only mean the passage was not
        // retrieved, so it gets the wider look below too; any other answer is final.
        if (first != null && first !is AnswerOutcome.NotFound) return first
        // The user's own name was told to M0; no passage may answer it (find() would say null anyway).
        if (ownNameStated && LabelledValues.asksForOwnName(question)) return null
        val query = LabelledValues.passageQuery(question) ?: return first
        val wider = topChunksFor(query, PERSONAL_PASSAGE_LIMIT)
        val all = (wider + chunks).distinctBy { it.chunkId }
        // The wider look has the last word; with no wider passages (retrieval failed) the first answer stands.
        val found = if (wider.isEmpty()) first else LabelledValues.find(question, all, ownNameStated)
        // Counts only: tells a search miss (no passage prints the label) from a copy miss (label
        // printed, no value read). The question and the passages are never logged.
        if (found == null) {
            LabelledValues.personalDiagnostics(question, all)?.let {
                android.util.Log.i("LocalChatRepository", "personal field not copied: $it wider=${wider.size}")
            }
        }
        return found
    }

    /**
     * Retrieval-augmented answer: [chunks] go into one prompt as numbered sources, so source [n] in
     * the model's text is `sources[n - 1]` on the card. The model is told to reply NOT_IN_FILES when
     * the passages do not cover the question, which becomes a "not in your files" card that still
     * lists the closest passages. Null when the model produced nothing usable.
     */
    private suspend fun groundedAnswer(
        generator: Generator,
        question: String,
        chunks: List<RankedChunk>,
        history: List<ConversationTurn>,
        liveDataTopics: List<LiveDataDetector.LiveTopic>
    ): AnswerPayload.Grounded? {
        val config = runtimeConfig()
        // Each passage is cut to the lines that mention the question, so the phone reads about 600
        // tokens instead of 1,300 before it answers; fact n is still chunks[n - 1].
        val allFacts = GroundedText.passageFacts(
            chunks.take(config.maxGroundingFacts),
            question,
            config.maxFactCharacters
        )
        val memory = alwaysOnMemory()
        fun promptFor(fit: GroundedText.PromptFit): String? = identityManager?.buildSystemPrompt(
            groundingFacts = allFacts.take(fit.factCount),
            maxFacts = fit.factCount,
            maxFactCharacters = fit.factCharacters,
            liveDataTopics = liveDataTopics,
            memoryBlock = memory.text
        )
        // Passages, the always-on memory, history and the reply share one context window; the
        // passages give way first so the prompt is never silently cut by the runtime.
        val historyCharacters = history.sumOf { it.text.length }.coerceAtMost(config.totalHistoryCharacters)
        val fit = GroundedText.fitToContext(
            start = GroundedText.PromptFit(
                factCount = minOf(allFacts.size, config.maxGroundingFacts),
                factCharacters = config.maxFactCharacters
            ),
            contextTokens = config.contextTokens,
            replyTokens = config.groundedTokenLimit + config.sentenceGraceTokens,
            otherCharacters = question.length + historyCharacters
        ) { candidate -> promptFor(candidate)?.length ?: 0 }
        val usedChunks = chunks.take(fit.factCount)
        val facts = allFacts.take(fit.factCount).map { it.take(fit.factCharacters) }
        val generated = streamAnswer(
            generator = generator,
            question = question,
            groundingFacts = facts,
            systemPrompt = promptFor(fit),
            history = history,
            injectedMemoryIds = memory.memoryIds,
            hideSentinel = true
        ) ?: return null

        val notInFiles = GroundedText.isNotInFiles(generated)
        val cleaned = if (notInFiles) "" else GroundedText.cleanCitations(generated, usedChunks.size)
        if (!notInFiles && cleaned.isBlank()) return null
        // The card lists the passages the answer rests on, one row per file page, and the answer's
        // [n] is renumbered to those rows. A "not in your files" card keeps every closest passage.
        val attribution = GroundedText.attribute(
            answer = cleaned,
            passages = usedChunks.map { it.text },
            keys = usedChunks.map { it.documentId to it.page }
        )
        val needles = GroundedText.evidenceTokens(cleaned) + GroundedText.queryNeedles(question)
        val sources = attribution.shown.map { index ->
            val chunk = usedChunks[index]
            sourceFor(
                documentId = chunk.documentId,
                documentName = chunk.documentName,
                page = chunk.page,
                snippet = GroundedText.snippetAround(chunk.text, needles, SOURCE_SNIPPET_CHARACTERS)
            )
        }
        val pending = pendingFileCount()
        if (notInFiles) {
            return AnswerPayload.Grounded(
                answer = "I couldn't find this in your files. These are the closest passages:",
                sources = sources,
                foundInFiles = false,
                pendingFileCount = pending
            )
        }
        return AnswerPayload.Grounded(
            answer = attribution.answer,
            sources = sources,
            foundInFiles = true,
            pendingFileCount = pending
        )
    }

    /**
     * Files the reader has chosen that are not searchable yet: no first pass done, not deleted, in a
     * selected folder, and not a failure that will never be retried. Zero when the count cannot be read.
     */
    private fun pendingFileCount(): Int = runCatching {
        val permanent = ImportStatusRules.PERMANENT_PASS_A_FAILURE_STAGES
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT COUNT(*) FROM documents d
            WHERE d.pass_a_done_at IS NULL AND d.deleted_at IS NULL
              AND (
                  d.folder_uri IS NULL OR EXISTS (
                      SELECT 1 FROM folders selected_folder
                      WHERE selected_folder.uri = d.folder_uri AND selected_folder.selected = 1
                  )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM import_failures f
                  WHERE f.uri = d.uri AND f.stage IN (${permanent.joinToString(",") { "?" }})
              )
            """.trimIndent(),
            permanent.toTypedArray()
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
    }.getOrDefault(0)

    private fun AnswerOutcome.toPayload(query: String = ""): AnswerPayload = when (this) {
        is AnswerOutcome.Found -> AnswerPayload.Found(
            entityLabel = label?.replace('_', ' ') ?: "MATCHING MEMORY",
            value = value,
            source = sourceFor(documentId, documentName, page, qrBoundsJson),
            isConfirmed = confidence >= 0.9
        )
        is AnswerOutcome.Ambiguous -> {
            val primary = candidates.firstOrNull()
                ?: return AnswerPayload.Conversation("Multiple possibilities were found in local memory.")
            AnswerPayload.Ambiguous(
                entityLabel = primary.label?.replace('_', ' ') ?: "MULTIPLE VALUES",
                primaryValue = primary.value,
                secondaryValues = candidates.drop(1).map {
                    SupersededValue(it.value, it.documentName.ifBlank { "Another source" })
                },
                source = sourceFor(
                    primary.documentId,
                    primary.documentName,
                    primary.page,
                    primary.qrBoundsJson
                ),
                totalValuesCount = candidates.size
            )
        }
        is AnswerOutcome.NotFound -> AnswerPayload.Conversation(
            if (query.isNotBlank()) "I couldn't find any note or document matching \"$query\" in your local memory. You can tell me to remember it whenever you'd like!"
            else "I couldn't find anything matching that in your local memory. You can tell me to remember it whenever you'd like!"
        )
    }

    private fun sourceFor(
        documentId: Long,
        documentName: String,
        page: Int?,
        qrBoundsJson: String? = null,
        /** The passage a grounded answer drew on, shown under the file name. */
        snippet: String = ""
    ): SourceProvenance {
        val db = dbHelper.readableDatabase
        val metadata = db.rawQuery(
            "SELECT mime_type, size_bytes, added_at FROM documents WHERE id = ?",
            arrayOf(documentId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                DocumentFacts(cursor.getString(0), cursor.getLong(1), cursor.getLong(2))
            } else {
                null
            }
        }
        val fileType = when {
            metadata?.mimeType?.contains("pdf", ignoreCase = true) == true -> FileType.PDF
            metadata?.mimeType?.startsWith("image/", ignoreCase = true) == true -> FileType.Image
            else -> FileType.Text
        }
        return SourceProvenance(
            documentId = "doc_$documentId",
            filename = documentName.ifBlank { "Saved memory" },
            fileType = fileType,
            pageNumber = page,
            fileSizeBytes = metadata?.sizeBytes ?: 0L,
            addedDateFormatted = metadata?.let { formatAddedDate(it.addedAt, ZoneId.systemDefault()) }.orEmpty(),
            contentSnippet = snippet,
            qrBoundsJson = qrBoundsJson
        )
    }

    private fun ensureChat(id: Long) = ensureChat(dbHelper.writableDatabase, id)

    private fun ensureChat(db: android.database.sqlite.SQLiteDatabase, id: Long) {
        val now = System.currentTimeMillis()
        db.insertWithOnConflict("chats", null, ContentValues().apply {
            put("id", id)
            put("title", "New chat")
            put("created_at", now)
            put("updated_at", now)
            put("pinned", 0)
        }, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun queryMessages(chatId: Long): List<ChatMessage> {
        val db = dbHelper.readableDatabase
        return db.rawQuery(
            "SELECT id, role, text, answer_json FROM messages WHERE chat_id = ? ORDER BY created_at ASC, id ASC",
            arrayOf(chatId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val isUser = cursor.getString(1) == "user"
                    add(
                        ChatMessage(
                            id = "message_${cursor.getLong(0)}",
                            sessionId = "chat_$chatId",
                            isUser = isUser,
                            timestampFormatted = "Recently",
                            userText = if (isUser) cursor.getString(2) else null,
                            answerPayload = if (isUser) null else cursor.getString(3)?.toPayloadOrNull()
                        )
                    )
                }
            }
        }
    }

    private fun chatIdFor(sessionId: String): Long? = when {
        sessionId == "session_01" -> DEFAULT_CHAT_ID
        sessionId.startsWith("chat_") -> sessionId.removePrefix("chat_").toLongOrNull()
        else -> null
    }

    private fun latestUserMessageId(chatId: Long): Long? = dbHelper.readableDatabase.rawQuery(
        "SELECT id FROM messages WHERE chat_id = ? AND role = 'user' ORDER BY created_at DESC, id DESC LIMIT 1",
        arrayOf(chatId.toString())
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }

    /**
     * Saves a fact a deterministic rule found, as a `rule`-origin memory at confidence 0.6. It runs in
     * its own transaction and is best effort: a failure is logged without the message text and the chat
     * carries on, because the user did not ask for this save. Returns the type the fact is now stored
     * under (also when it was already known), or null when nothing is stored.
     */
    private fun saveLearnedFact(fact: RuleMemory, sourceMessageId: Long, now: Long): MemoryType? {
        val writer = transactionalMemoryRepository ?: return null
        val db = dbHelper.writableDatabase
        val outcome = try {
            db.beginTransaction()
            try {
                writer.writeMemoryInTransaction(
                    db, fact.text, Category.Notes, sourceMessageId, now, MemoryWrite.rule(fact)
                ).also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        } catch (failure: Exception) {
            android.util.Log.w("LocalChatRepository", "Could not save a learned memory", failure)
            return null
        }
        if (outcome.created) {
            writer.notifyChanged(now)
            // The new memory's chunk has no vector yet; this wakes the semantic rebuild.
            ImportStatusNotifier.notifyChanged()
            if (outcome.supersededCount > 0) writer.onContentSoftDeleted?.invoke()
        }
        return outcome.item.memoryType ?: MemoryType.Note
    }

    private fun rememberCommand(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return null

        // 1. Prefix match: e.g. "remember meeting at 4pm", "hey remember my wifi pass is 32010"
        val prefix = Regex(
            "^(?:hey|hi|hello|please|kripya|bhai|yaar)?\\s*(?:remember|note|save|yaad\\s+rakhna|yaad\\s+rakho)\\s*(?:that|this|it|ki)?\\s*[:,-]?\\s*",
            RegexOption.IGNORE_CASE
        )
        val prefixMatch = prefix.find(trimmed)
        if (prefixMatch != null && prefixMatch.range.last < trimmed.length - 1) {
            val extracted = trimmed.substring(prefixMatch.range.last + 1).trim()
            if (extracted.isNotBlank()) return extracted
        }

        // 2. Suffix match: e.g. "my wifi pass is 32010\nremember it", "my wifi pass is 32010, remember this", "mera wifi pass 32010 hai yaad rakhna"
        val suffix = Regex(
            "[\\s,.:;-]+(?:please\\s+)?(?:remember\\s+(?:this|it)?|yaad\\s+rakhna|yaad\\s+rakho|note\\s+(?:this|it)?)\\s*$",
            RegexOption.IGNORE_CASE
        )
        val suffixMatch = suffix.find(trimmed)
        if (suffixMatch != null && suffixMatch.range.first > 0) {
            var extracted = trimmed.substring(0, suffixMatch.range.first).trim()
            extracted = extracted.replace(
                Regex("^(?:hey|hi|hello|please|bhai|yaar)\\s*[:,-]?\\s*", RegexOption.IGNORE_CASE),
                ""
            ).trim()
            if (extracted.isNotBlank()) return extracted
        }

        return null
    }

    private fun conversationalReply(text: String): String? {
        val trimmed = text.trim()
        val lower = trimmed.lowercase()
        val assistantName = identityManager?.identity?.value?.assistantName ?: "MyMemo"

        // 1. Greetings: "hi", "hello", "hey", "namaste", "good morning", "yo", "sup"
        if (lower.matches(Regex("^(?:hi|hello|hey|hey\\s+there|namaste|hlo|helo|good\\s+(?:morning|afternoon|evening|night)|yo|sup|hola)[!.,?\\s]*$"))) {
            return "Hello! I'm $assistantName, your personal on-device memory assistant. How can I help you today?"
        }

        // 2. How are you / small talk: "how are you", "kaise ho", "kya hal hai", "whats up"
        if (lower.matches(Regex("^(?:how\\s+are\\s+you(?:\\s+doing)?|kaise\\s+ho|kya\\s+hal(?:\\s+hai)?|sab\\s+badhiya|what(?:'?s|\\s+is)\\s+up)[!.,?\\s]*$"))) {
            return "I'm doing well, ready to help! You can ask me to recall any saved information or give me new notes to remember."
        }

        // 3. Identity / Capability: "who are you", "what can you do", "help", "kya kar sakte ho"
        if (lower.matches(Regex("^(?:who\\s+are\\s+you|what\\s+are\\s+you|tum\\s+kaun\\s+ho|what\\s+can\\s+you\\s+do|help|help\\s+me|kya\\s+kar\\s+sakte\\s+ho)[!.,?\\s]*$"))) {
            return "I'm $assistantName, your completely offline personal memory companion. I keep your passwords, notes, documents, and important facts safe on your phone and answer your questions instantly without sending data to the cloud."
        }

        // 4. Courtesies / Acknowledgements: "thank you", "thanks", "ok", "okay", "cool", "great", "nice"
        if (lower.matches(Regex("^(?:thank\\s+you|thanks|thx|ty|shukriya|dhanyawad|great|awesome|cool|nice|ok|okay|theek\\s+hai|got\\s+it)[!.,?\\s]*$"))) {
            return "You're welcome! Let me know if you need to find or remember anything else."
        }

        // 5. Goodbyes: "bye", "goodbye", "alvida", "see you"
        if (lower.matches(Regex("^(?:bye|goodbye|bye\\s+bye|see\\s+you|alvida|cya)[!.,?\\s]*$"))) {
            return "Goodbye! Your memories are stored safely right here on your phone."
        }

        return null
    }

    private fun isPersonalMemoryQuery(text: String): Boolean {
        val trimmed = text.trim()
        val lower = trimmed.lowercase()

        // 1. Possessive personal indicators
        val personalPronouns = setOf(
            "my", "mera", "meri", "mere", "our", "hamara", "hamari", "mine",
            "मेरा", "मेरी", "मेरे", "हमारा", "हमारी", "हमारे"
        )
        // Letters of any script: an ASCII-only split left a Devanagari question with no words.
        val tokens = lower.split(Regex("[^\\p{L}\\p{M}\\p{N}_]+")).filter { it.isNotBlank() }
        if (tokens.any { it in personalPronouns }) return true

        // 2. Explicit memory / document storage references
        val memoryDocKeywords = setOf(
            "remember", "yaad", "saved", "save", "note", "notes", "document", "documents",
            "file", "files", "pdf", "record", "records"
        )
        if (tokens.any { it in memoryDocKeywords }) return true

        // 3. Credential and personal entity keywords
        val credentialKeywords = setOf(
            "wifi", "password", "pass", "pin", "pan", "aadhaar", "aadhar",
            "gstin", "ifsc", "passport", "license", "licence", "secret", "cvv", "otp"
        )
        if (tokens.any { it in credentialKeywords || it.startsWith("wifi") }) return true

        // 4. Phrases asking about stored items or recall
        val recallPhrases = listOf(
            "what did i", "where did i", "did i tell", "did i save", "did i note",
            "kaha rakha", "kya save", "kya likha", "maine kya", "batao mera", "btao mera",
            "what is my", "mera kya", "meri kya", "mere kya"
        )
        if (recallPhrases.any { lower.contains(it) }) return true

        return false
    }

    private fun isMatchRelevantToQuery(query: String, chunkText: String): Boolean {
        val stopWords = setOf(
            "what", "is", "are", "was", "were", "my", "your", "the", "a", "an", "and", "or",
            "in", "on", "at", "to", "for", "of", "with", "from", "by", "about",
            "mera", "meri", "mere", "kya", "hai", "hain", "tha", "thi", "the", "ka", "ki", "ke",
            "batao", "dikhao", "show", "tell", "give", "please", "me", "how", "much", "many",
            "मेरा", "मेरी", "मेरे", "क्या", "है", "हैं", "था", "थी", "का", "की", "के", "में", "को",
            "बताओ", "दिखाओ", "कितना", "कितने", "कितनी"
        )
        val genericAttributes = setOf(
            "password", "passwords", "pin", "pins", "number", "numbers", "id", "ids",
            "code", "codes", "date", "dates", "status", "report", "doc", "document", "documents",
            "file", "files", "note", "notes", "detail", "details", "info", "information",
            "account", "accounts", "login", "credentials", "val", "value"
        )
        // \p{M} keeps a Devanagari vowel sign inside its word instead of splitting the word there.
        val queryWords = query.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
            .filter { it.isNotBlank() && it !in stopWords }
        if (queryWords.isEmpty()) return true

        val chunkLower = chunkText.lowercase()
        val distinguishingWords = queryWords.filterNot { it in genericAttributes }
        if (distinguishingWords.isNotEmpty()) {
            return distinguishingWords.any { chunkLower.contains(it) }
        }
        return queryWords.any { chunkLower.contains(it) }
    }

    private fun isQuestion(text: String): Boolean = MessageShape.isQuestion(text)

    private fun isGibberish(text: String): Boolean = MessageShape.isGibberish(text)

    private fun isSystemAcknowledgment(text: String): Boolean {
        val lower = text.trim().lowercase()
        val patterns = listOf(
            "understood. i will adhere",
            "understood. i will",
            "i will adhere to all",
            "i will adhere to the",
            "adhere to all the grounding rules",
            "prioritize providing verified facts",
            "please proceed with your questions",
            "i understand and will follow",
            "i will follow all the rules",
            "i will strictly adhere",
            "i am ready to answer your questions based on",
            "please provide the facts"
        )
        return patterns.any { lower.contains(it) }
    }

    private fun isLookup(text: String): Boolean {
        val trimmed = text.trim()
        if (isGibberish(trimmed)) return false
        if (isQuestion(trimmed)) return false
        if (conversationalReply(trimmed) != null) return false

        // Exclude assignments, commands, equations
        if (trimmed.contains("=") || trimmed.contains(":") || trimmed.contains("is", ignoreCase = true)) {
            return false
        }

        val conversationalWords = setOf(
            "hi", "hello", "hey", "hlo", "helo", "ok", "okay", "bye", "good", "bad", "cool",
            "nice", "great", "thanks", "thank", "yes", "no", "yo", "sup", "hm", "hmm", "hmmm",
            "uh", "um", "well", "so", "sure", "fine", "yeah", "nah", "pls", "please"
        )

        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.all { it.lowercase() in conversationalWords }) return false

        val substantiveWords = words.filter { word ->
            word.length >= 3 && word.lowercase() !in conversationalWords && word.any { it.isLetterOrDigit() }
        }
        return substantiveWords.isNotEmpty() && words.size <= 4
    }

    /**
     * The sentence-shape auto-save. [MemoryCapture.decide] calls it only after the explicit command
     * and the deterministic rules found nothing, and only when "Learn from chats" is on.
     */
    private fun extractSentenceShapeFact(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isBlank() || isGibberish(trimmed)) return null

        // If it's a question, lookup, or greeting, never treat as a fact to remember
        if (isQuestion(trimmed)) return null
        if (isLookup(trimmed)) return null
        if (conversationalReply(trimmed) != null) return null

        val lower = trimmed.lowercase()

        // 2. Key-value assignments or updates (e.g. "wifi pass updated now = 94y59", "pass = 1234", "new pass is 9999")
        if (trimmed.contains("=") || trimmed.contains(Regex("\\bupdated\\s+(?:to|now)?\\b", RegexOption.IGNORE_CASE)) ||
            trimmed.contains(Regex("\\bchanged\\s+to\\b", RegexOption.IGNORE_CASE)) ||
            trimmed.contains(Regex("\\bnew\\s+\\w+\\s+is\\b", RegexOption.IGNORE_CASE))) {
            return trimmed
        }

        // 3. Declarative statements with personal info or facts (e.g. "my wifi pass is 32010", "car number is ...")
        // Must NOT start with question prefixes or typos like "cwhat"
        val hasFactVerb = trimmed.contains(":") || lower.contains(Regex("\\b(?:is|are|was|hai|tha)\\b"))
        if (hasFactVerb && (
            lower.startsWith("my ") || lower.startsWith("mera ") || lower.startsWith("meri ") ||
            trimmed.contains(Regex("\\b(?:pass|password|code|pin|number|phone|email|address|birthday|meeting|appointment|flight)\\b", RegexOption.IGNORE_CASE))
        )) {
            return trimmed
        }

        // 4. Substantive declarative statements with scheduling/location (e.g. "meeting with Rohan at 4pm")
        val words = trimmed.split(Regex("\\s+"))
        if (words.size >= 3 && !isLookup(trimmed)) {
            val relationWords = listOf("meeting", "appointment", "flight", "doctor", "party", "lunch", "dinner")
            if (words.any { it.lowercase() in relationWords } && words.any { it.lowercase() in listOf("at", "on", "in", "with", "for") }) {
                return trimmed
            }
        }

        return null
    }

    private fun AnswerPayload.toJson(): JSONObject = when (this) {
        is AnswerPayload.Found -> JSONObject().put("kind", "found").put("label", entityLabel).put("value", value)
            .put("confirmed", isConfirmed).put("source", source.toJson())
        is AnswerPayload.Ambiguous -> JSONObject().put("kind", "ambiguous").put("label", entityLabel)
            .put("value", primaryValue).put("source", source.toJson()).put("total", totalValuesCount)
            .put("secondary", JSONArray().apply { secondaryValues.forEach { put(it.toJson()) } })
        is AnswerPayload.NotFound -> JSONObject().put("kind", "not_found").put("query", query)
            .put("suggestion", suggestedEntityName).put("action", addActionLabel)
        is AnswerPayload.SavedMemory -> JSONObject().put("kind", "saved").put("id", memoryId).put("title", title)
            .put("category", category.name).put("snippet", snippet).put("undone", isUndone)
        is AnswerPayload.Error -> JSONObject().put("kind", "error").put("message", errorMessage)
        is AnswerPayload.Conversation -> JSONObject().put("kind", "conversation").put("message", message)
        is AnswerPayload.Grounded -> JSONObject().put("kind", "grounded").put("answer", answer)
            .put("sources", JSONArray().apply { sources.forEach { put(it.toJson()) } })
            .put("foundInFiles", foundInFiles).put("pendingFileCount", pendingFileCount)
        AnswerPayload.VagueThinking -> JSONObject().put("kind", "thinking")
    }

    private fun String.toPayloadOrNull(): AnswerPayload? = runCatching {
        val json = JSONObject(this)
        when (json.getString("kind")) {
            "found" -> AnswerPayload.Found(
                entityLabel = json.getString("label"), value = json.getString("value"),
                source = json.getJSONObject("source").toSource(), isConfirmed = json.optBoolean("confirmed", true)
            )
            "ambiguous" -> AnswerPayload.Ambiguous(
                entityLabel = json.getString("label"), primaryValue = json.getString("value"),
                secondaryValues = json.getJSONArray("secondary").toValues(),
                source = json.getJSONObject("source").toSource(), totalValuesCount = json.optInt("total", 2)
            )
            "not_found" -> AnswerPayload.NotFound(json.optString("query"), json.optString("suggestion", "memory"), json.optString("action", "Add memory"))
            "saved" -> AnswerPayload.SavedMemory(
                memoryId = json.getString("id"),
                title = json.getString("title"),
                category = Category.valueOf(json.getString("category")),
                snippet = json.optString("snippet"),
                isUndone = json.optBoolean("undone", false)
            )
            "error" -> AnswerPayload.Error(json.optString("message"))
            "conversation" -> AnswerPayload.Conversation(json.getString("message"))
            "grounded" -> AnswerPayload.Grounded(
                answer = json.getString("answer"),
                sources = json.getJSONArray("sources").toSources(),
                foundInFiles = json.optBoolean("foundInFiles", true),
                pendingFileCount = json.optInt("pendingFileCount", 0)
            )
            else -> null
        }
    }.getOrNull()

    private fun SourceProvenance.toJson(): JSONObject = JSONObject()
        .put("documentId", documentId).put("filename", filename).put("fileType", fileType.name)
        .put("page", pageNumber).put("size", fileSizeBytes).put("date", addedDateFormatted)
        .put("snippet", contentSnippet).put("qrBounds", qrBoundsJson)

    private fun JSONObject.toSource(): SourceProvenance = SourceProvenance(
        documentId = getString("documentId"), filename = getString("filename"),
        fileType = FileType.valueOf(getString("fileType")),
        pageNumber = if (isNull("page")) null else getInt("page"),
        fileSizeBytes = optLong("size"),
        addedDateFormatted = optString("date"),
        contentSnippet = optString("snippet"),
        qrBoundsJson = if (isNull("qrBounds")) null else optString("qrBounds").takeIf(String::isNotBlank)
    )

    private fun JSONArray.toSources(): List<SourceProvenance> = buildList {
        for (index in 0 until length()) add(getJSONObject(index).toSource())
    }

    private fun JSONArray.toValues(): List<SupersededValue> = buildList {
        for (index in 0 until length()) {
            val value = getJSONObject(index)
            add(SupersededValue(value.getString("value"), value.getString("date"), value.optBoolean("current")))
        }
    }

    private fun SupersededValue.toJson(): JSONObject = JSONObject()
        .put("value", value).put("date", dateFormatted).put("current", isCurrent)

    private data class DocumentFacts(val mimeType: String?, val sizeBytes: Long, val addedAt: Long)

    private companion object {
        const val DEFAULT_CHAT_ID = 1L
        /** The excerpt kept on each source of a grounded answer. */
        const val SOURCE_SNIPPET_CHARACTERS = 300
        /** Passages searched for a printed "Name / Father's Name / Date of Birth" when the model's own passages hold none. */
        const val PERSONAL_PASSAGE_LIMIT = 12
    }
}

/**
 * Which history section a chat belongs in, from the day it was last used. Calendar days in [zone],
 * not 24-hour windows, so a chat from 23:50 last night is "Yesterday" at 00:10. A week is the last
 * seven calendar days including today, so it never depends on the locale's first day of the week.
 * A timestamp in the future (clock change) counts as today.
 */
internal fun chatHistoryGroupFor(updatedAt: Long, now: Long, zone: ZoneId): ChatHistoryGroup {
    val daysAgo = daysBetween(updatedAt, now, zone)
    return when {
        daysAgo <= 0 -> ChatHistoryGroup.Today
        daysAgo == 1L -> ChatHistoryGroup.Yesterday
        daysAgo < 7 -> ChatHistoryGroup.ThisWeek
        else -> ChatHistoryGroup.Earlier
    }
}

/** Time for today and yesterday, weekday for this week, date after that. */
internal fun formatChatTimestamp(
    updatedAt: Long,
    now: Long,
    zone: ZoneId,
    locale: Locale = Locale.getDefault()
): String {
    val moment = Instant.ofEpochMilli(updatedAt).atZone(zone)
    return when (chatHistoryGroupFor(updatedAt, now, zone)) {
        ChatHistoryGroup.Today, ChatHistoryGroup.Yesterday -> moment.format(DateTimeFormatter.ofPattern("HH:mm", locale))
        ChatHistoryGroup.ThisWeek -> moment.format(DateTimeFormatter.ofPattern("EEE", locale))
        ChatHistoryGroup.Earlier -> moment.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }
}

/** "12 Mar 2026", the form the source row and source sheet show. Blank when the date is unknown. */
internal fun formatAddedDate(addedAt: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String =
    if (addedAt <= 0L) {
        ""
    } else {
        Instant.ofEpochMilli(addedAt).atZone(zone).format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }

private fun daysBetween(then: Long, now: Long, zone: ZoneId): Long =
    ChronoUnit.DAYS.between(
        Instant.ofEpochMilli(then).atZone(zone).toLocalDate(),
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    )

/**
 * Message-shape checks used before any model runs. Lifted out of the repository so they can be
 * unit-tested directly: the space-stripping bug below was only ever caught by driving the app.
 */
internal object MessageShape {

    private val WH_WORDS = setOf("what", "where", "when", "who", "which", "why", "how", "whose", "whom")

    // English verbs that open a question ("is my PAN saved") or a request ("tell me my GST"), but
    // sit in the middle of a plain statement ("my PAN is ABCDE1234F"), so only the first word counts.
    private val LEADING_VERBS = setOf(
        "is", "are", "can", "could", "do", "does", "did",
        "tell", "show", "find", "search", "lookup", "check"
    )

    // Hindi puts the question word mid-sentence or at the end ("mera naam kya hai"), so these count
    // anywhere in the message.
    private val HINGLISH_MARKERS = setOf(
        "kya", "kaha", "kahan", "kab", "kaun", "kaise", "kitna", "kitne",
        "batao", "btao", "dikhana", "dhundo",
        "क्या", "कहाँ", "कहां", "कब", "कौन", "कैसे", "कितना", "कितने", "कितनी", "बताओ", "दिखाओ"
    )

    /**
     * True when the message asks for something instead of stating something. It decides whether the
     * sentence-shape auto-save may keep the message as a fact.
     *
     * This used to match a question word anywhere in the message, and as a prefix or suffix of any
     * word, so "my PAN is ABCDE1234F" and "the island trip is on friday" counted as questions and
     * almost nothing was ever saved from a plain statement. Now a "?" always means a question,
     * wh-words and English verbs count at the start of the message, and Hinglish markers count as
     * whole words anywhere. Words are never matched by prefix or suffix.
     */
    fun isQuestion(text: String): Boolean {
        val lower = text.trim().lowercase()
        if (lower.contains('?')) return true
        val tokens = lower.split(Regex("[^\\p{L}\\p{M}\\p{N}_]+")).filter { it.isNotBlank() }
        val first = tokens.firstOrNull() ?: return false
        if (first in WH_WORDS || first in LEADING_VERBS) return true
        return tokens.any { it in HINGLISH_MARKERS }
    }

    /**
     * True only when the whole message looks like a keyboard smash.
     *
     * This used to strip every space and test the message as one long string, which meant real
     * sentences failed the consonant-cluster test across word boundaries: "remember my IFSC is
     * HDFC0000123" collapses to "…ifscishdfc…", five consonants in a row, and the app answered
     * "I didn't quite catch that" to a perfectly clear instruction. Words are judged one at a time
     * now, words containing digits are left alone because identifiers are supposed to look like
     * that, and one odd word in a real sentence no longer condemns the sentence.
     */
    fun isGibberish(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        if (words.isEmpty()) return false
        val judged = words.filter { word ->
            val letters = word.filter(Char::isLetter)
            // Identifiers, codes and numbers are meant to look unpronounceable. The vowel and
            // keyboard-row tests below only mean something for the Latin alphabet: a Hindi word in
            // Devanagari has no Latin vowel, so every Hindi question used to be called a smash.
            letters.length >= 3 && word.none(Char::isDigit) && letters.all { it in 'a'..'z' || it in 'A'..'Z' }
        }
        if (judged.isEmpty()) return false
        // A word in another script is a real word these tests cannot judge, like one sensible word.
        if (words.any { word -> word.any { it.isLetter() && it !in 'a'..'z' && it !in 'A'..'Z' } }) return false
        return judged.all { isGibberishWord(it.filter(Char::isLetter).lowercase()) }
    }

    private fun isGibberishWord(cleaned: String): Boolean {
        val vowels = setOf('a', 'e', 'i', 'o', 'u')
        val legitimateVowellessWords = setOf(
            "why", "by", "my", "cry", "dry", "fly", "fry", "ply", "pry", "shy", "sky", "spy",
            "try", "gym", "lynx", "myth", "sync", "rhythm", "hmm", "hmmm", "pls", "thx"
        )
        if (cleaned !in legitimateVowellessWords) {
            if (cleaned.none { it in vowels }) return true
            if (cleaned.contains(Regex("[bcdfghjklmnpqrstvwxz]{5,}"))) return true
        }
        if (cleaned.matches(Regex("^(.)\\1{3,}$"))) return true
        val smashes = listOf(
            "asdf", "sdfg", "dfgh", "fghj", "ghjk", "hjkl", "qwer", "wert", "erty", "rtyu",
            "tyui", "yuio", "uiop", "zxcv", "xcvb", "cvbn", "vbnm"
        )
        return smashes.any { cleaned.contains(it) }
    }
}

/**
 * The text rules of a grounded answer, kept pure so they can be unit-tested. The model is asked to
 * cite sources as [1], [2] and to reply with the exact word [NOT_IN_FILES] when the passages do not
 * cover the question.
 */
internal object GroundedText {

    const val NOT_IN_FILES = "NOT_IN_FILES"

    // At most two digits: a source list never passes 6, and "[2024]" or "[12345]" in an answer is a
    // year or a reference number that must survive.
    private val CITATION = Regex("\\[(\\d{1,2}(?:\\s*,\\s*\\d{1,2})*)]")

    /** Conservative English average; Hindi and digit-heavy text use more tokens per character. */
    private const val CHARACTERS_PER_TOKEN = 3

    /** Chat template markers around system, history and question; not measured, kept generous. */
    private const val TEMPLATE_OVERHEAD_TOKENS = 64

    /** Below this a passage is too short to answer from; drop a whole passage instead. */
    private const val MIN_FACT_CHARACTERS = 160

    data class PromptFit(val factCount: Int, val factCharacters: Int)

    /**
     * Shrinks the passages until the estimated prompt plus the reply fits [contextTokens]: first each
     * passage is shortened to [MIN_FACT_CHARACTERS], then the lowest-ranked passages are dropped, at
     * least one is kept. [promptCharacters] builds the real system prompt for a candidate and returns
     * its length, so the estimate follows whatever the persona, rules and memory block weigh today.
     * The estimate is by characters, not tokens; llama.cpp tokenisation is not exposed to Kotlin.
     */
    fun fitToContext(
        start: PromptFit,
        contextTokens: Int,
        replyTokens: Int,
        otherCharacters: Int,
        promptCharacters: (PromptFit) -> Int
    ): PromptFit {
        var fit = start
        repeat(MAX_FIT_STEPS) {
            val tokens = (promptCharacters(fit) + otherCharacters) / CHARACTERS_PER_TOKEN +
                replyTokens + TEMPLATE_OVERHEAD_TOKENS
            if (tokens <= contextTokens) return fit
            fit = when {
                fit.factCharacters > MIN_FACT_CHARACTERS ->
                    fit.copy(factCharacters = maxOf(MIN_FACT_CHARACTERS, fit.factCharacters * 3 / 4))
                fit.factCount > 1 -> fit.copy(factCount = fit.factCount - 1)
                else -> return fit
            }
        }
        return fit
    }

    // ---- Passages: only the lines that can answer the question go into the prompt ----

    /**
     * Characters of passage text shared by all passages of one prompt. The phone reads every token of
     * the prompt before it writes one: 1,344 tokens took 28.5 s on a OnePlus Nord CE4 (~47 tokens/s,
     * measured 2026-11-11), so it was 750. With the prefix KV cache the fixed instructions are not read
     * again, and 210 new tokens took 1.4 s (2026-11-22); 750 characters (one ~400-character chunk)
     * left the model answering "not in your files" when the line it needed was in the next chunk.
     * Measured 2026-11-22 with three passages: 1,500 characters made the prompt 841 tokens and a
     * follow-up 10.1 s (was 2.1-2.4 s); 1,000 keeps the lines with the question's words from all
     * three passages for roughly a third of that extra reading.
     */
    const val PASSAGE_TEXT_BUDGET = 1_000

    /** A passage is never cut below this, so two or three short lines of a statement still fit. */
    const val MIN_PASSAGE_CHARACTERS = 120

    /** A camera or export file name can be 60+ characters; the heading keeps the start, where the name is. */
    const val MAX_NAME_CHARACTERS = 40

    private const val PASSAGE_GAP = " … "
    private val NON_WORD = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val SENTENCE_END = Regex("(?<=[.!?\\u0964])\\s+")
    private const val WORD_BEFORE = "(?<![\\p{L}\\p{N}\\p{M}])"
    private const val WORD_AFTER = "(?![\\p{L}\\p{N}\\p{M}])"

    /** Words of a question that say what kind of answer is wanted, not what it is about. */
    private val QUESTION_STOPWORDS = setOf(
        "what", "which", "who", "whom", "whose", "when", "where", "why", "how", "is", "are", "was", "were",
        "am", "be", "do", "does", "did", "the", "an", "of", "to", "in", "on", "at", "for", "from", "by",
        "with", "and", "or", "my", "me", "mine", "our", "your", "you", "it", "its", "this", "that", "these",
        "those", "tell", "show", "give", "please", "can", "could", "would", "will", "has", "have", "had",
        "there", "about", "any", "much", "many",
        // Hinglish
        "mera", "meri", "mere", "mujhe", "hamara", "kya", "kaun", "kaise", "kab", "kahan", "kitna",
        "kitni", "kitne", "hai", "hain", "tha", "thi", "ka", "ki", "ke", "ko", "se", "mein", "par", "aur",
        "batao", "bata", "dikhao", "kripya",
        // Devanagari: mera, meri, mere, mujhe, kya, kaun, hai, hain, tha, thi, ka, ki, ke, ko, se, mein, par, aur, batao
        "मेरा", "मेरी", "मेरे",
        "मुझे", "क्या", "कौन", "है",
        "हैं", "था", "थी", "का", "की", "के",
        "को", "से", "में", "पर", "और",
        "बताओ"
    )

    /**
     * The words of [question] that a passage line has to contain to be about it: lower case, in the
     * order asked, without filler such as "what is my". Short identifiers ("pan", "no", "id") stay.
     */
    fun questionTerms(question: String): List<String> =
        question.lowercase().split(NON_WORD).filter { it.length >= 2 && it !in QUESTION_STOPWORDS }.distinct()

    /**
     * Text each passage may use: [PASSAGE_TEXT_BUDGET] shared equally, never below
     * [MIN_PASSAGE_CHARACTERS] and never above the per-passage limit of the device tier.
     */
    fun passageCap(count: Int, factCharacters: Int): Int =
        (PASSAGE_TEXT_BUDGET / count.coerceAtLeast(1)).coerceAtLeast(MIN_PASSAGE_CHARACTERS).coerceAtMost(factCharacters)

    /**
     * One fact per chunk, "(file, page n) text", in the order of [chunks] so that source [n] in the
     * prompt stays `chunks[n - 1]`. The text of each is cut to the lines that mention a word of
     * [question] (see [trimPassage]).
     */
    fun passageFacts(chunks: List<RankedChunk>, question: String, factCharacters: Int): List<String> {
        val terms = questionTerms(question)
        val cap = passageCap(chunks.size, factCharacters)
        return chunks.map { chunk ->
            val page = chunk.page?.let { ", page $it" }.orEmpty()
            "(${chunk.documentName.take(MAX_NAME_CHARACTERS)}$page) ${trimPassage(chunk.text, terms, cap)}"
        }
    }

    /**
     * Cuts [text] to at most [cap] characters, keeping the lines (sentences, for a long paragraph) that
     * contain a question word plus one neighbour on each side, because a value sits next to its label
     * ("Name:" above or beside it). The line with the most question words is kept first; matches are
     * joined with a gap marker. Nothing matching, or no usable question word: the head of the passage.
     * The idea is from MobileRAG (arXiv 2507.01079): a small model reads only the part that can answer.
     */
    fun trimPassage(text: String, terms: List<String>, cap: Int): String {
        val whole = text.trim()
        if (whole.length <= cap) return whole
        if (terms.isEmpty()) return head(whole, cap)
        val patterns = terms.map(::termPattern)
        val units = whole.lineSequence().map(String::trim).filter(String::isNotEmpty)
            .flatMap { if (it.length > cap) it.split(SENTENCE_END).asSequence() else sequenceOf(it) }
            .filter(String::isNotBlank).toList()
        val hits = units.indices
            .map { it to patterns.count { pattern -> pattern.containsMatchIn(units[it]) } }
            .filter { (_, matched) -> matched > 0 }
            .sortedWith(compareBy({ -it.second }, { it.first }))
            .map { it.first }
        if (hits.isEmpty()) return head(whole, cap)
        if (units[hits.first()].length > cap) return window(units[hits.first()], patterns, cap)
        val chosen = sortedSetOf<Int>()
        for (hit in hits) {
            // Widest first: both neighbours, then the one after (a value follows its label), then alone.
            val options = listOf(listOf(hit - 1, hit, hit + 1), listOf(hit, hit + 1), listOf(hit))
            for (option in options) {
                val trial = (chosen + option.filter { it in units.indices }).toSortedSet()
                if (join(units, trial).length <= cap) {
                    chosen.addAll(trial)
                    break
                }
            }
        }
        return join(units, chosen)
    }

    /** A question word as a regex: at the start of a word, and a whole word when it has 1-2 letters. */
    private fun termPattern(term: String): Regex {
        // "accounts" in the question finds "Account" in the file.
        val stem = if (term.length >= 5 && term.endsWith("s") && !term.endsWith("ss")) term.dropLast(1) else term
        val end = if (stem.length <= 2) WORD_AFTER else ""
        return Regex(WORD_BEFORE + Regex.escape(stem) + end, RegexOption.IGNORE_CASE)
    }

    private fun join(units: List<String>, picked: Collection<Int>): String = buildString {
        var previous = -2
        for (index in picked) {
            if (isNotEmpty()) append(if (index == previous + 1) "\n" else PASSAGE_GAP)
            append(units[index])
            previous = index
        }
    }

    private fun head(text: String, cap: Int): String {
        if (text.length <= cap) return text
        val cut = text.take(cap)
        val space = cut.lastIndexOf(' ')
        return (if (space > cap / 2) cut.substring(0, space) else cut).trimEnd()
    }

    /** [cap] characters of one long line, the first question word a quarter of the way in, on word edges. */
    private fun window(text: String, patterns: List<Regex>, cap: Int): String {
        val hit = patterns.mapNotNull { it.find(text)?.range?.first }.minOrNull() ?: 0
        val start = (hit - cap / 4).coerceIn(0, (text.length - cap).coerceAtLeast(0))
        val end = (start + cap).coerceAtMost(text.length)
        var from = start
        if (from > 0) text.indexOf(' ', from).takeIf { it in 0 until hit }?.let { from = it + 1 }
        var to = end
        if (to < text.length) text.lastIndexOf(' ', to).takeIf { it > hit }?.let { to = it }
        return text.substring(from, to).trim()
    }

    private const val MAX_FIT_STEPS = 24
    private val REPEATED_SPACES = Regex("[ \\t]{2,}")
    private val SPACE_BEFORE_PUNCTUATION = Regex(" +([.,;:!?])")

    /**
     * True when the model said the sources do not cover the question: the sentinel anywhere in the
     * text, or the whole text is only the start of it from "NOT_" on (a reply the reader stopped
     * half-way). A bare "No" is a real answer to a yes/no question and does not count.
     */
    fun isNotInFiles(text: String): Boolean =
        text.contains(NOT_IN_FILES, ignoreCase = true) || isSentinelPrefix(text, minLength = 4)

    /** True while the streamed text is, or may still turn into, the sentinel, so the bubble must not show it. */
    fun hidesWhileStreaming(partial: String): Boolean =
        partial.trimStart().startsWith(NOT_IN_FILES, ignoreCase = true) || isSentinelPrefix(partial, minLength = 1)

    private fun isSentinelPrefix(text: String, minLength: Int): Boolean {
        val head = text.trim().uppercase()
        return head.length >= minLength && NOT_IN_FILES.startsWith(head)
    }

    /**
     * Keeps only citations that point at a real source. [n] with n above [sourceCount] or below 1 is
     * removed, "[1, 2]" becomes "[1][2]" so every citation is one number, and the spaces a removed
     * citation leaves behind are tidied. Text without a bad citation is returned trimmed and untouched.
     */
    fun cleanCitations(text: String, sourceCount: Int): String {
        var changed = false
        val cleaned = CITATION.replace(text) { match ->
            val numbers = match.groupValues[1].split(',').map { it.trim().toIntOrNull() }
            val valid = numbers.filterNotNull().filter { it in 1..sourceCount }.distinct()
            if (valid.size != numbers.size || numbers.size > 1) changed = true
            valid.joinToString("") { "[$it]" }
        }
        if (!changed) return cleaned.trim()
        return cleaned
            .replace(REPEATED_SPACES, " ")
            .replace(SPACE_BEFORE_PUNCTUATION, "\$1")
            .trim()
    }

    /** The sources a card shows, as indexes into the passages the model saw, and the answer renumbered to match. */
    data class Attribution(val answer: String, val shown: List<Int>)

    /**
     * Which passages the answer rests on. The model saw every passage, but the card lists only:
     * 1. the passages it cited, in order of first citation; else
     * 2. the passages that contain a distinctive token of the answer (a number, an ID); else
     * 3. every passage (nothing to go on, so nothing is hidden).
     * Passages with the same [keys] (same file and page) collapse into one row. Citations in the
     * answer are renumbered to the shown order, so [n] on the card is still the n-th row.
     */
    fun attribute(answer: String, passages: List<String>, keys: List<Any>): Attribution {
        require(passages.size == keys.size) { "one key per passage" }
        val cited = CITATION.findAll(answer)
            .flatMap { match -> match.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }
            .filter { it in 1..passages.size }
            .map { it - 1 }
            .distinct()
            .toList()
        val chosen = cited.ifEmpty {
            val evidence = evidenceTokens(answer)
            passages.indices.filter { i -> evidence.any { passages[i].contains(it, ignoreCase = true) } }
        }.ifEmpty { passages.indices.toList() }

        val shown = ArrayList<Int>()
        val rowOfKey = HashMap<Any, Int>()
        val rowOfPassage = HashMap<Int, Int>()
        for (index in chosen) {
            val row = rowOfKey.getOrPut(keys[index]) { shown.add(index); shown.size }
            rowOfPassage[index] = row
        }
        // A citation of a passage that was merged or hidden points at its file's row, or is dropped.
        val renumbered = CITATION.replace(answer) { match ->
            match.groupValues[1].split(',')
                .mapNotNull { it.trim().toIntOrNull() }
                .mapNotNull { n -> rowOfPassage[n - 1] ?: keys.getOrNull(n - 1)?.let(rowOfKey::get) }
                .distinct()
                .joinToString("") { "[$it]" }
        }.replace(ADJACENT_SAME_CITATION, "$1")
        return Attribution(answer = renumbered, shown = shown)
    }

    /**
     * Up to [maxCharacters] of [text], starting a little before the first [needles] hit so the line
     * under the file name shows why it matched. The start of the text when nothing matches.
     */
    fun snippetAround(text: String, needles: List<String>, maxCharacters: Int): String {
        val hit = needles.asSequence()
            .filter { it.isNotBlank() }
            .map { text.indexOf(it, ignoreCase = true) }
            .firstOrNull { it >= 0 }
            ?: return text.take(maxCharacters)
        if (hit <= SNIPPET_LEAD) return text.take(maxCharacters)
        val wordStart = text.lastIndexOf(' ', hit - SNIPPET_LEAD).let { if (it < 0) hit - SNIPPET_LEAD else it + 1 }
        return "…" + text.substring(wordStart).take(maxCharacters)
    }

    /** Tokens of the answer that identify a passage on their own: anything with a digit, three characters or longer. */
    fun evidenceTokens(answer: String): List<String> = answer
        .replace(CITATION, " ")
        .split(Regex("[\\s,;:()]+"))
        .map { it.trim('.', '!', '?', '"', '\'') }
        .filter { token -> token.length >= 3 && token.any(Char::isDigit) }
        .distinct()

    /** Words of the question worth finding in a passage: four characters or longer, question filler dropped. */
    fun queryNeedles(question: String): List<String> = question.lowercase()
        .split(Regex("[^\\p{L}\\p{N}\\p{M}]+"))
        .filter { it.length >= 4 && it !in QUESTION_FILLER }
        .distinct()

    private val QUESTION_FILLER = setOf(
        "what", "which", "where", "when", "your", "this", "that", "with", "from", "have", "file",
        "files", "show", "tell", "please", "mera", "meri", "mere", "kahan", "kaunsa", "batao", "dikhao"
    )
    private const val SNIPPET_LEAD = 40
    private val ADJACENT_SAME_CITATION = Regex("(\\[\\d+])\\1+")
}
