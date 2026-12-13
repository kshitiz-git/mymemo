package app.m0.intelligence.device

/**
 * Every number the inference path is allowed to use. Nothing that appears here may also exist as a
 * literal anywhere else — that rule is the whole point of the type, and it is what stopped a
 * 512-token micro-batch from quietly reserving 518.75 MiB on a 2 GB phone.
 */
data class RuntimeConfig(
    val contextTokens: Int,
    val microBatchTokens: Int,
    val threads: Int,
    /** Reply length when the model is answering from its own knowledge. */
    val openTokenLimit: Int,
    /** Reply length when the model is summarising the user's own documents. */
    val groundedTokenLimit: Int,
    /** How far past the limit the model may run to finish the sentence it is in the middle of. */
    val sentenceGraceTokens: Int,
    /** Earlier messages replayed so a follow-up question makes sense. */
    val historyTurns: Int,
    val historyCharactersPerTurn: Int,
    /** How many retrieved document excerpts may enter the prompt, and how long each may be. */
    val maxGroundingFacts: Int,
    val maxFactCharacters: Int,
    /** Why this shape was chosen. Shown verbatim in Advanced settings. */
    val reason: String,
    /** The model this shape was chosen for. Empty when no model was involved (legacy default). */
    val modelId: String = "",
    /**
     * Threads for reading the prompt (prefill), which is compute-bound; 0 = same as [threads].
     * Decoding is memory-bound and gains nothing from extra slow cores, prefill may.
     */
    val batchThreads: Int = 0
) {
    val totalHistoryCharacters: Int get() = historyTurns * historyCharactersPerTurn

    /** What a resource kill is blamed on; see [PoisonLedger]. */
    val shapeKey: ShapeKey get() = ShapeKey(modelId, contextTokens, microBatchTokens)

    companion object {
        /**
         * What every build before 2026-09-04 used on every phone, kept as the floor of last resort
         * and as the baseline a policy result can be compared against in tests.
         */
        val LEGACY_DEFAULT = RuntimeConfig(
            contextTokens = 2048,
            microBatchTokens = 128,
            threads = 4,
            openTokenLimit = 144,
            // 96 cut a multi-source answer with [n] citations off mid-sentence.
            groundedTokenLimit = 256,
            sentenceGraceTokens = 0,
            historyTurns = 4,
            historyCharactersPerTurn = 300,
            maxGroundingFacts = 6,
            maxFactCharacters = 600,
            reason = "Fixed legacy defaults"
        )
    }
}

/** The shape ladders the policy engine walks down until a configuration fits the budget. */
internal object ConfigLadders {
    val CONTEXT = intArrayOf(4096, 3072, 2048, 1536, 1024, 768, 512)
    val MICRO_BATCH = intArrayOf(256, 128, 96, 64, 32)
}
