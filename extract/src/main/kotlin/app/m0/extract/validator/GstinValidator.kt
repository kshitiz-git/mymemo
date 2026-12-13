package app.m0.extract.validator

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.normalizer.OcrNormalizer

object GstinValidator {

    private val GSTIN_REGEX = Regex("\\b(?:0[1-9]|[12][0-9]|3[0-8])[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]\\b")
    // The final three characters are entity number, literal Z, then checksum.
    // Only positions whose kind is known are repaired; X positions are preserved.
    private const val GSTIN_MASK = "NNAAAAANNNNAXZX"
    private val GSTIN_WINDOW_REGEX = Regex(
        "(?<![A-Za-z0-9])" +
            "(?:[0-9OILSZGB][ -]*){2}" +
            "(?:[A-Z0-9][ -]*){5}" +
            "(?:[0-9OILSZGB][ -]*){4}" +
            "[A-Z0-9][ -]*[1-9A-Z0-9][ -]*Z[ -]*[A-Z0-9]" +
            "(?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE
    )

    fun findCandidates(text: String): List<GstinCandidate> {
        val results = mutableListOf<GstinCandidate>()

        GSTIN_WINDOW_REGEX.findAll(text).forEach { match ->
            val raw = match.value
            val (repaired, wasRepaired) = OcrNormalizer.repairFixedFormat(raw, GSTIN_MASK)

            if (isValidFormat(repaired)) {
                val checksumOk = verifyChecksum(repaired)
                results.add(
                    GstinCandidate(
                        raw = raw,
                        normalised = repaired,
                        charStart = match.range.first,
                        charEnd = match.range.last + 1,
                        checksumStatus = if (checksumOk) ChecksumStatus.PASSED else ChecksumStatus.FAILED,
                        wasRepaired = wasRepaired
                    )
                )
            }
        }

        return results
    }

    fun isValidFormat(gstin: String): Boolean {
        if (gstin.length != 15) return false
        val stateCode = gstin.substring(0, 2).toIntOrNull() ?: return false
        if (stateCode !in 1..38) return false
        if (gstin[13] != 'Z') return false
        return GSTIN_REGEX.matches(gstin)
    }

    fun verifyChecksum(gstin: String): Boolean {
        if (gstin.length != 15) return false
        val code = { c: Char ->
            when (c) {
                in '0'..'9' -> c - '0'
                in 'A'..'Z' -> c - 'A' + 10
                else -> -1
            }
        }

        var sum = 0
        for (i in 0..13) {
            val charVal = code(gstin[i])
            if (charVal == -1) return false
            val factor = if (i % 2 == 0) 1 else 2
            val product = charVal * factor
            sum += (product / 36) + (product % 36)
        }

        val expected = (36 - (sum % 36)) % 36
        val actual = code(gstin[14])
        return actual == expected
    }

    fun calculateCheckDigit(gstin14: String): Char {
        require(gstin14.length == 14) { "Input must be exactly 14 characters" }
        val code = { c: Char -> if (c in '0'..'9') c - '0' else c - 'A' + 10 }
        var sum = 0
        for (i in 0..13) {
            val charVal = code(gstin14[i])
            val factor = if (i % 2 == 0) 1 else 2
            val product = charVal * factor
            sum += (product / 36) + (product % 36)
        }
        val expected = (36 - (sum % 36)) % 36
        return if (expected < 10) ('0' + expected) else ('A' + (expected - 10))
    }
}

data class GstinCandidate(
    val raw: String,
    val normalised: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus,
    val wasRepaired: Boolean
)
