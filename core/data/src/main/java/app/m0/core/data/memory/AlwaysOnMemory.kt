package app.m0.core.data.memory

import app.m0.core.domain.model.MemoryType

/** A current memory that may go into every prompt. */
data class AlwaysOnCandidate(
    val id: Long,
    val text: String,
    /** The stored `memories.kind`. */
    val kind: String,
    val pinned: Boolean,
    val createdAt: Long
)

/** What goes into the system prompt: the rendered [text] (null when nothing fits) and the rows it holds. */
data class AlwaysOnBlock(val text: String?, val memoryIds: List<Long>) {
    companion object {
        val EMPTY = AlwaysOnBlock(null, emptyList())
    }
}

/**
 * The always-on memory layer (PERSONAL_MEMORY_ARCHITECTURE.md §5 step 1 and 5): pinned memories and
 * every explicit, note, identity and preference memory, packed under a hard token budget.
 *
 * The budget is `contextTokens x 0.25`, so a 1024-token context gives memory 256 tokens and a
 * 4096-token context gives 1024, with no branch. Tokens are estimated as characters / 4 (rounded up):
 * the app has no tokenizer outside the model runtime, and an estimate that is slightly high only
 * leaves a few spare tokens. The header counts against the budget.
 *
 * Order, highest priority first: pinned, then explicit and note, then identity, then preference;
 * newest first inside a group. The block is cut at the first memory that does not fit, so what is
 * dropped is always the lowest priority and a smaller memory further down never jumps the queue.
 */
object AlwaysOnMemory {

    const val BUDGET_FRACTION = 0.25
    const val CHARS_PER_TOKEN = 4

    /** One memory may not take more than this many characters, so a pasted paragraph cannot starve the rest. */
    const val MAX_LINE_CHARS = 240

    /** The stored kinds the always-on layer reads even when a memory is not pinned. */
    val ALWAYS_ON_KINDS: List<String> = listOf(
        MemoryType.Explicit.storedKind,
        MemoryType.Note.storedKind,
        MemoryType.Identity.storedKind,
        MemoryType.Preference.storedKind
    )

    const val HEADER =
        "WHAT THE USER HAS TOLD YOU (saved on this phone, in their own words). " +
            "Use it when it helps; never recite it unprompted:"

    fun budgetTokens(contextTokens: Int): Int =
        if (contextTokens <= 0) 0 else (contextTokens * BUDGET_FRACTION).toInt()

    fun estimateTokens(text: String): Int = (text.length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN

    /** 0 pinned, 1 explicit or note, 2 identity, 3 preference, 4 any other kind that is not pinned (not always-on). */
    private fun groupOf(candidate: AlwaysOnCandidate): Int = when {
        candidate.pinned -> 0
        candidate.kind == MemoryType.Explicit.storedKind || candidate.kind == MemoryType.Note.storedKind -> 1
        candidate.kind == MemoryType.Identity.storedKind -> 2
        candidate.kind == MemoryType.Preference.storedKind -> 3
        else -> 4
    }

    /**
     * True for a memory that is a value to look up rather than a fact about the person: it names a
     * secret (password, PIN, OTP, CVV) or carries an identifier (6+ digits, or an 8+ character
     * letter-and-digit code such as a PAN, GSTIN or passport number). Such a memory stays out of the
     * always-on layer, so the model never sees it on unrelated turns and cannot volunteer it; it is
     * still found by retrieval when the user asks for it.
     */
    fun isLookupValue(text: String): Boolean {
        if (SECRET_WORDS.containsMatchIn(text)) return true
        return TOKEN_SPLIT.split(text).any { token ->
            val digits = token.count(Char::isDigit)
            digits >= 6 || (token.length >= 8 && digits > 0 && token.any(Char::isLetter))
        }
    }

    /** Highest priority first. Candidates outside the always-on kinds and not pinned are dropped, as are look-up values. */
    fun order(candidates: List<AlwaysOnCandidate>): List<AlwaysOnCandidate> =
        candidates.filter { groupOf(it) < 4 && !isLookupValue(it.text) }
            .sortedWith(
                compareBy<AlwaysOnCandidate> { groupOf(it) }
                    .thenByDescending { it.createdAt }
                    .thenByDescending { it.id }
            )

    fun line(text: String): String {
        val flat = text.trim().replace(WHITESPACE, " ")
        val shortened = if (flat.length > MAX_LINE_CHARS) flat.take(MAX_LINE_CHARS - 3).trimEnd() + "..." else flat
        return "- $shortened"
    }

    /** Packs [candidates] under [budgetTokens]; the rendered block never costs more than that estimate. */
    fun pack(candidates: List<AlwaysOnCandidate>, budgetTokens: Int): AlwaysOnBlock {
        var remaining = budgetTokens - estimateTokens(HEADER + "\n")
        if (remaining <= 0) return AlwaysOnBlock.EMPTY
        val lines = ArrayList<String>()
        val ids = ArrayList<Long>()
        for (candidate in order(candidates)) {
            val line = line(candidate.text)
            if (line.length <= 2) continue // an empty memory costs nothing and says nothing
            val cost = estimateTokens(line + "\n")
            if (cost > remaining) break
            remaining -= cost
            lines += line
            ids += candidate.id
        }
        if (lines.isEmpty()) return AlwaysOnBlock.EMPTY
        return AlwaysOnBlock(HEADER + "\n" + lines.joinToString("\n"), ids)
    }

    private val WHITESPACE = Regex("\\s+")
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val SECRET_WORDS = Regex(
        "\\b(password|passwd|passcode|pass|pwd|pin|m-?pin|otp|cvv|security code)\\b",
        RegexOption.IGNORE_CASE
    )
}
