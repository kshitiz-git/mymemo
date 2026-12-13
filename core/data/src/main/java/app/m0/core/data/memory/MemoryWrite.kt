package app.m0.core.data.memory

import app.m0.core.domain.model.MemoryItem
import app.m0.core.domain.model.MemoryType

/**
 * Where a memory row came from (`memories.origin`; the architecture doc calls the column `source`).
 * Only these values are written. `model` and `document` are reserved for M5 and are never produced here.
 */
object MemoryOrigin {
    const val USER_COMMAND = "user_command"
    const val RULE = "rule"
}

/** Confidence written with a memory. A rule is a guess about the user, a command is not. */
object MemoryConfidence {
    const val EXPLICIT = 1.0
    const val RULE = 0.6

    /** The sentence-shape auto-save keeps the whole sentence, so it is surer than a rule but not a command. */
    const val SENTENCE_SHAPE = 0.8
}

/**
 * The typed columns of one memory write. A plain note has no subject, predicate or object, so it is
 * never deduplicated and never superseded, exactly as before kinds existed.
 */
data class MemoryWrite(
    val type: MemoryType = MemoryType.Note,
    val subject: String? = null,
    val predicate: String? = null,
    val objectText: String? = null,
    val confidence: Double = MemoryConfidence.EXPLICIT,
    val origin: String = MemoryOrigin.USER_COMMAND
) {
    val kind: String get() = type.storedKind

    companion object {
        /** What a note typed in the Memory tab, or kept from a chat card, has always been. */
        val NOTE = MemoryWrite()

        /** A "remember ..." command. [structured] fills subject/predicate/object when the text is a known shape. */
        fun explicit(structured: RuleMemory? = null) = MemoryWrite(
            type = MemoryType.Explicit,
            subject = structured?.subject,
            predicate = structured?.predicate,
            objectText = structured?.objectText,
            confidence = MemoryConfidence.EXPLICIT,
            origin = MemoryOrigin.USER_COMMAND
        )

        /** A fact a deterministic rule found in a chat message. Never confirmed, never a Saved card. */
        fun rule(fact: RuleMemory) = MemoryWrite(
            type = fact.type,
            subject = fact.subject,
            predicate = fact.predicate,
            objectText = fact.objectText,
            confidence = MemoryConfidence.RULE,
            origin = MemoryOrigin.RULE
        )

        /** The older sentence-shape auto-save: the whole sentence, as a note, labelled as learned. */
        val SENTENCE_SHAPE = MemoryWrite(
            type = MemoryType.Note,
            confidence = MemoryConfidence.SENTENCE_SHAPE,
            origin = MemoryOrigin.RULE
        )
    }
}

/**
 * What a write did. [created] is false when the same fact was already current and nothing was added;
 * [item] is then the row that already held it. [supersededCount] is how many older rows this write
 * replaced; the caller schedules the purge after its transaction commits when it is above zero.
 */
data class MemoryWriteOutcome(
    val item: MemoryItem,
    val created: Boolean,
    val supersededCount: Int = 0
)
