package app.m0.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.ChatMessage
import app.m0.core.domain.model.ChatSession
import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.repository.ChatRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The question behind a failed answer: the user turn closest before it. Null when the failed
 * message is not in the list or nothing was asked before it.
 */
internal fun failedQuestionFor(messages: List<ChatMessage>, failedMessageId: String): String? {
    val index = messages.indexOfFirst { it.id == failedMessageId }
    if (index <= 0) return null
    return messages.subList(0, index).lastOrNull { it.isUser }?.userText?.takeIf { it.isNotBlank() }
}

/** Scroll the chat shown for [sessionId] to [messageId] (a [ChatMessage.id]). */
data class MessageReveal(val sessionId: String, val messageId: String)

class ChatViewModel(
    private val chatRepository: ChatRepository
) : ViewModel() {

    private val _currentSessionId = MutableStateFlow("session_01")
    val currentSessionId: StateFlow<String> = _currentSessionId.asStateFlow()

    val messages: StateFlow<List<ChatMessage>> = _currentSessionId
        .flatMapLatest { sessionId -> chatRepository.getMessages(sessionId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val sessions: StateFlow<List<ChatSession>> = chatRepository.getSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _messageToReveal = MutableStateFlow<MessageReveal?>(null)

    /** A message to scroll to once its chat has loaded; null when nothing is pending. */
    val messageToReveal: StateFlow<MessageReveal?> = _messageToReveal.asStateFlow()

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    /** Null while idle; "" once a question is accepted; the growing answer while it is written. */
    val streamingAnswer: StateFlow<String?> = chatRepository.streamingAnswer

    /** Why answers are limited right now (for example, no model fits this phone), or null. */
    val runtimeNotice: StateFlow<String?> = chatRepository.runtimeNotice

    private var sendJob: Job? = null

    fun onInputTextChanged(newText: String) {
        _inputText.value = newText
    }

    fun sendMessage(text: String? = null) {
        // One answer at a time. A local model holds a single context, so a second question sent
        // during generation only queued behind the first and came back with the same reply.
        if (sendJob?.isActive == true) return
        val messageToSend = (text ?: _inputText.value).trim()
        if (messageToSend.isBlank()) return

        _inputText.value = ""
        sendJob = viewModelScope.launch {
            chatRepository.sendMessage(_currentSessionId.value, messageToSend)
        }
    }

    /** Asks the question behind a failed answer again. Ignored while another answer is being written. */
    fun retry(failedMessageId: String) {
        failedQuestionFor(messages.value, failedMessageId)?.let { sendMessage(it) }
    }

    /** Stops the answer in progress; whatever has been written is kept. */
    fun stopGeneration() {
        sendJob?.cancel()
    }

    fun startNewChat() {
        _messageToReveal.value = null
        viewModelScope.launch {
            val newSessionId = chatRepository.createNewSession()
            _currentSessionId.value = newSessionId
        }
    }

    fun selectSession(sessionId: String) {
        _messageToReveal.value = null
        _currentSessionId.value = sessionId
    }

    /**
     * Opens [sessionId] and asks the chat screen to scroll to [messageId] (the message a memory was
     * saved from) once that chat's messages are on screen. A null [messageId] just opens the chat.
     */
    fun openSession(sessionId: String, messageId: String?) {
        _currentSessionId.value = sessionId
        _messageToReveal.value = messageId?.let { MessageReveal(sessionId, it) }
    }

    /** The chat screen calls this after it has scrolled, so the request is used once. */
    fun messageRevealed() {
        _messageToReveal.value = null
    }

    fun deleteSession(sessionId: String, deletePreservedMemories: Boolean) {
        viewModelScope.launch {
            chatRepository.deleteSession(sessionId, deletePreservedMemories)
            if (_currentSessionId.value == sessionId) {
                val remaining = sessions.value.filterNot { it.id == sessionId }
                if (remaining.isNotEmpty()) {
                    _currentSessionId.value = remaining.first().id
                } else {
                    startNewChat()
                }
            }
        }
    }

    fun undoRemember(memoryId: String) {
        viewModelScope.launch {
            chatRepository.undoRemember(memoryId)
        }
    }

    private val _memoryBeingEdited = MutableStateFlow<MemoryItem?>(null)

    /** Non-null while the edit sheet for a remembered memory should be open. */
    val memoryBeingEdited: StateFlow<MemoryItem?> = _memoryBeingEdited.asStateFlow()

    /** Opens the editor for a memory the chat saved; [onMissing] runs if it no longer exists. */
    fun editRemembered(memoryId: String, onMissing: () -> Unit) {
        viewModelScope.launch {
            val memory = chatRepository.findMemory(memoryId)
            if (memory == null) onMissing() else _memoryBeingEdited.value = memory
        }
    }

    fun dismissMemoryEdit() {
        _memoryBeingEdited.value = null
    }

    fun saveMemoryEdit(text: String, category: Category, isPinned: Boolean) {
        val memory = _memoryBeingEdited.value ?: return
        viewModelScope.launch {
            chatRepository.updateMemory(memory.id, text, category, isPinned)
        }
    }
}
