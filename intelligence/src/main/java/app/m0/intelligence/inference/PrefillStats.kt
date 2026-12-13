package app.m0.intelligence.inference

/**
 * How much of one prompt the KV cache already held when the answer began: [reusedTokens] of the
 * [promptTokens] were taken from it, and the phone decoded only the rest. Only counts, never text.
 */
data class PrefillStats(val promptTokens: Int, val reusedTokens: Int) {

    /** The fragment the generator's `timing:` log line carries. */
    fun describe(): String = "prefixReused=$reusedTokens of $promptTokens"

    companion object {
        /** Shown when the native side reports nothing, e.g. because the answer never started. */
        const val UNKNOWN = "prefixReused=n/a"

        /**
         * Reads the native `[prompt tokens, reused tokens]` pair. A pair that cannot be right (wrong
         * length, an empty prompt, more reused than read) is dropped rather than logged as a fact.
         */
        fun fromNative(values: IntArray?): PrefillStats? {
            if (values == null || values.size != 2) return null
            val (prompt, reused) = values
            if (prompt <= 0 || reused < 0 || reused > prompt) return null
            return PrefillStats(prompt, reused)
        }

        fun describe(values: IntArray?): String = fromNative(values)?.describe() ?: UNKNOWN
    }
}
