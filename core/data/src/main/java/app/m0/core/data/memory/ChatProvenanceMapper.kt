package app.m0.core.data.memory

import app.m0.core.domain.model.ChatProvenance
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The longest excerpt of a chat message the memory detail screen shows. */
internal const val CHAT_EXCERPT_MAX_CHARS = 120

private const val SOURCE_KIND_CHAT = "chat"

/**
 * The start of a chat message for display: whitespace runs (newlines, tabs, doubled spaces) become one
 * space, and anything past [maxChars] is cut with an ellipsis so the result is never longer than
 * [maxChars]. A cut never splits a surrogate pair (an emoji would otherwise end as a lone half).
 */
internal fun chatExcerpt(text: String?, maxChars: Int = CHAT_EXCERPT_MAX_CHARS): String {
    val clean = text.orEmpty().trim().replace(Regex("\\s+"), " ")
    if (clean.length <= maxChars) return clean
    var cut = maxChars - 1
    if (cut > 0 && clean[cut - 1].isHighSurrogate()) cut--
    return clean.substring(0, cut).trimEnd() + "…"
}

/**
 * Builds a memory's chat provenance from the columns one LEFT JOIN of `memories` to `messages` to `chats`
 * returns. Null when the memory did not come from a chat.
 *
 * [chatId] is the joined message's `chat_id`, null when no message row joined. `memories.message_id` is
 * `ON DELETE SET NULL` and `messages.chat_id` is `ON DELETE CASCADE`, so deleting a chat while keeping its
 * memories leaves `source_kind = 'chat'` with no message: the excerpt is gone with it and only the
 * memory's own [memoryCreatedAt] is left to show. [chatDeletedAt] is the chat's soft-delete stamp; the app
 * deletes chats outright today, but a stamped chat is treated as deleted too, with its excerpt kept.
 */
internal fun chatProvenanceOf(
    sourceKind: String?,
    messageId: Long?,
    chatId: Long?,
    chatDeletedAt: Long?,
    messageText: String?,
    messageCreatedAt: Long?,
    memoryCreatedAt: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): ChatProvenance? {
    if (sourceKind != SOURCE_KIND_CHAT && messageId == null) return null
    if (messageId == null || chatId == null) {
        return ChatProvenance(
            sessionId = null,
            messageId = null,
            excerpt = "",
            dateFormatted = formatProvenanceDate(memoryCreatedAt, zone, locale)
        )
    }
    return ChatProvenance(
        // The id formats ChatRepository hands to the chat screen: "chat_<chats.id>", "message_<messages.id>".
        sessionId = if (chatDeletedAt == null) "chat_$chatId" else null,
        messageId = "message_$messageId",
        excerpt = chatExcerpt(messageText),
        dateFormatted = formatProvenanceDate(messageCreatedAt ?: memoryCreatedAt, zone, locale)
    )
}

/** "12 Mar 2026", blank when the stamp is unknown (zero or negative). */
internal fun formatProvenanceDate(epochMillis: Long, zone: ZoneId, locale: Locale): String =
    if (epochMillis <= 0L) {
        ""
    } else {
        Instant.ofEpochMilli(epochMillis).atZone(zone).format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }
