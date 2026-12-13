package app.m0.intelligence.engine

import app.m0.intelligence.model.RankedChunk
import java.text.Normalizer

/**
 * How many of the selected passages go into the prompt. Every passage costs the phone about 0.2 s of
 * reading per 10 tokens (~47 tokens/s measured on a OnePlus Nord CE4, 2026-11-11), so a passage that
 * cannot help is not sent. Pure, so it is unit-tested with made-up scores.
 */
internal object AdaptivePassages {

    /**
     * A passage stays while its score is at least this share of the best score. Rank fusion gives a
     * chunk found by both rankers about twice the score of a chunk found by one (2/61 against 1/61),
     * so 0.6 keeps everything both rankers like and drops the tail only one of them found.
     */
    const val RELATIVE_MARGIN = 0.6

    /**
     * A passage whose score falls to less than this share of the one before it ends the list: a cliff
     * in the scores, not a slow slope. Right after the best passage this is the "top clearly
     * dominates" case, and one passage (two, when the runner-up is close) goes to the model.
     */
    const val CLIFF = 0.75

    /**
     * The best this many candidates always go, whatever their scores. With rank fusion a chunk found
     * by only one ranker scores half of one found by both, so the margin alone sent one passage of
     * ~400 characters and the 1B model answered "not in your files" whenever the line it needed sat
     * in the second or third chunk (reported by Kshitiz on the phone, 2026-11-22). Three is what
     * small-model RAG pipelines usually send; the prefix KV cache made the extra reading cheap
     * (~1.4 s for 210 new tokens, measured the same day).
     */
    const val MIN_KEPT = 3

    /**
     * Walks [candidates] (best first, as [ChunkSelection] and the reranker leave them) and keeps the
     * best [MIN_KEPT] always, then each next one while it is within [RELATIVE_MARGIN] of the best and has not
     * fallen off a [CLIFF]. A candidate in [exactTermIds] (a keyword hit that contains the question's
     * words, see [ExactTerms]) is kept even after the list has ended, because the exact word the
     * reader asked about is the most likely place for the answer. At most [cap] are kept, so there is
     * one whenever there is any candidate and [cap] is positive.
     */
    fun select(
        candidates: List<RankedChunk>,
        cap: Int,
        exactTermIds: Set<Long> = emptySet()
    ): List<RankedChunk> {
        if (cap <= 0 || candidates.isEmpty()) return emptyList()
        val best = candidates.first()
        // Scores that are not positive (nothing to compare) are treated as flat.
        if (best.score <= 0.0) return candidates.take(cap)
        val kept = ArrayList<RankedChunk>(minOf(cap, candidates.size))
        kept.add(best)
        var previousScore = best.score
        var ended = false
        for (index in 1 until candidates.size) {
            if (kept.size >= cap) break
            val candidate = candidates[index]
            if (index < MIN_KEPT && candidate.score > 0.0) {
                kept.add(candidate)
                previousScore = candidate.score
                continue
            }
            if (!ended) {
                if (candidate.score >= best.score * RELATIVE_MARGIN && candidate.score >= previousScore * CLIFF) {
                    kept.add(candidate)
                    previousScore = candidate.score
                    continue
                }
                ended = true
            }
            if (candidate.chunkId in exactTermIds) kept.add(candidate)
        }
        return kept
    }
}

/** Which chunks contain every word of the question, so the adaptive cut never drops them. */
internal object ExactTerms {

    /** Words shorter than this ("a", "s" from "father's") say nothing about a passage. */
    private const val MIN_TERM_LENGTH = 2

    /**
     * The chunk ids in [chunks] whose text has every word of [prefixTerms] (the `word*` terms the
     * keyword search used, see [LocalKeywordFtsQuery.terms]) at the start of a word. That is what the
     * strict keyword search means by a hit; a chunk the relaxed search found through some of the
     * words only does not qualify. No usable word gives an empty set.
     */
    fun containingAll(chunks: List<RankedChunk>, prefixTerms: List<String>): Set<Long> {
        val terms = prefixTerms.map { it.removeSuffix("*") }.filter { it.length >= MIN_TERM_LENGTH }
        if (terms.isEmpty()) return emptySet()
        val hits = HashSet<Long>()
        for (chunk in chunks) {
            val text = Normalizer.normalize(chunk.text, Normalizer.Form.NFKC).lowercase()
            if (terms.all { startsAWord(text, it) }) hits.add(chunk.chunkId)
        }
        return hits
    }

    private fun startsAWord(text: String, term: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(term, from)
            if (at < 0) return false
            if (at == 0 || !isWordCharacter(text[at - 1])) return true
            from = at + 1
        }
    }

    // Letters, combining marks (Devanagari vowel signs) and digits, like the keyword search's tokens.
    private fun isWordCharacter(ch: Char): Boolean = when (Character.getType(ch).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
        Character.MODIFIER_LETTER, Character.OTHER_LETTER,
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> ch == '_'
    }
}
