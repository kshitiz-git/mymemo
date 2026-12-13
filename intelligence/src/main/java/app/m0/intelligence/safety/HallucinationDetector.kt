package app.m0.intelligence.safety

object HallucinationDetector {

    // Do not use a word boundary here: it misses identifiers such as Z9876543 because a letter
    // and a digit are both "word" characters to the regex engine. The hard gate must inspect
    // every run of three or more digits, including runs inside alphanumeric IDs and hyphenated
    // licence numbers.
    private val NUMERIC_TOKEN_REGEX = Regex("(?<![0-9])[0-9]{3,}(?![0-9])")

    /**
     * Checks if all multi-digit numeric tokens generated in [draftAnswer]
     * are present verbatim in [groundingFacts].
     * Returns true if safe, false if hallucinated numbers are detected.
     */
    fun isGrounded(draftAnswer: String, groundingFacts: String): Boolean {
        val numbersInDraft = NUMERIC_TOKEN_REGEX.findAll(draftAnswer).map { it.value }.toSet()
        if (numbersInDraft.isEmpty()) return true

        for (num in numbersInDraft) {
            if (!groundingFacts.contains(num)) {
                // Hallucinated number detected!
                return false
            }
        }

        return true
    }

    /** Shown in place of an identifier the model wrote that the user's data does not contain. */
    const val REDACTION = "[not in your data]"

    // A digit run that may be grouped by single spaces or hyphens ("98765 43210", "1234-5678-9012").
    private val DIGIT_GROUP_REGEX = Regex("(?<![\\p{L}\\p{N}])\\d+(?:[ -]\\d+)*(?![\\p{L}\\p{N}])")
    // A letter-and-digit code such as a PAN, GSTIN, IFSC or passport number.
    private val CODE_REGEX = Regex("(?<![\\p{L}\\p{N}])[A-Za-z0-9]{8,}(?![\\p{L}\\p{N}])")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]")
    // An amount: currency-marked (₹ 950, Rs. 28,000, INR 1200), comma-grouped (28,000 or 1,00,000)
    // or a bare five-digit number. Plain numbers of up to four digits (years, units) are not amounts.
    private val AMOUNT_REGEX = Regex(
        "(?:₹|(?<![\\p{L}\\p{N}])(?i:rs|inr)\\.?)\\s?\\d(?:[\\d,]*\\d)?(?:\\.\\d+)?" +
            "|(?<![\\p{L}\\p{N},.])\\d{1,3}(?:,\\d{2,3})+(?:\\.\\d+)?(?![\\p{N}])" +
            // A five-digit run inside a spaced or hyphenated number ("98765 43210") is part of an
            // identifier, which the identifier rule below judges as a whole.
            "|(?<![\\p{L}\\p{N},.])(?<!\\d[ -])\\d{5}(?:\\.\\d+)?(?![\\p{L}\\p{N}])(?![ -]\\d)"
    )
    private val NUMBER_REGEX = Regex("\\d(?:[\\d,]*\\d)?(?:\\.\\d+)?")

    /**
     * Decision 4.3, enforced at the output: the model never produces an identifier or a value.
     * Every identifier-shaped token in [generated] (6+ digits, optionally grouped, or an 8+ character
     * letter-and-digit code) that does not appear in [grounding] - compared with spaces, hyphens and
     * case ignored - is replaced with [REDACTION]. So is every amount (see [AMOUNT_REGEX]) whose value
     * is not a number in [grounding]: "Rs 30,000" when the rent agreement says "Rs. 28,000.00" (q30 of
     * the made-up benchmark, 2026-11-24). Years and other short plain numbers pass.
     * [grounding] must hold everything the model was given: question, facts, system prompt, history.
     * While the answer is still streaming ([complete] false) an amount at the very end may still be
     * growing ("Rs 28," before "000"), so it is judged only once more text follows it.
     * [checkAmounts] false leaves amounts alone: a general question answered without the user's
     * files ("what is 15% of 2000") computes amounts that are not claims about their data.
     */
    fun redactUngroundedIdentifiers(
        generated: String,
        grounding: String,
        complete: Boolean = true,
        checkAmounts: Boolean = true
    ): String {
        if (generated.none(Char::isDigit)) return generated
        val known = normalise(grounding)
        fun grounded(token: String) = normalise(token).let { it.isNotEmpty() && known.contains(it) }
        val knownAmounts = NUMBER_REGEX.findAll(grounding).mapNotNullTo(HashSet()) { amountValue(it.value) }
        val withoutAmounts = if (!checkAmounts) generated else AMOUNT_REGEX.replace(generated) { match ->
            val stillGrowing = !complete &&
                generated.substring(match.range.last + 1).all { it == ',' || it == '.' }
            val value = NUMBER_REGEX.find(match.value)?.value?.let(::amountValue)
            if (stillGrowing || value == null || value in knownAmounts) match.value else REDACTION
        }
        val withoutNumbers = DIGIT_GROUP_REGEX.replace(withoutAmounts) { match ->
            val digits = match.value.count(Char::isDigit)
            if (digits >= 6 && !grounded(match.value)) REDACTION else match.value
        }
        return CODE_REGEX.replace(withoutNumbers) { match ->
            val token = match.value
            val isCode = token.any(Char::isDigit) && token.any(Char::isLetter)
            if (isCode && !grounded(token)) REDACTION else token
        }
    }

    private fun normalise(text: String): String = text.replace(NON_ALNUM, "").uppercase()

    /** "28,000.00", "28000" and "28,000" are one value; a grouping comma never changes it. */
    private fun amountValue(number: String): java.math.BigDecimal? =
        number.replace(",", "").toBigDecimalOrNull()?.stripTrailingZeros()
}
