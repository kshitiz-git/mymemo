package app.m0.extract.validator

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.normalizer.OcrNormalizer

object AadhaarValidator {

    private val AADHAAR_REGEX = Regex("\\b[2-9][0-9]{3}[\\s\\-]?[0-9]{4}[\\s\\-]?[0-9]{4}\\b")

    // Verhoeff algorithm tables
    private val MULTIPLICATION_TABLE = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5),
        intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
        intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7),
        intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8),
        intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
        intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2),
        intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3),
        intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0)
    )

    private val PERMUTATION_TABLE = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4),
        intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
        intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7),
        intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0),
        intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
        intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5),
        intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8)
    )

    private val INVERSE_TABLE = intArrayOf(0, 4, 3, 2, 1, 5, 6, 7, 8, 9)

    fun findCandidates(text: String): List<AadhaarCandidate> {
        val results = mutableListOf<AadhaarCandidate>()

        AADHAAR_REGEX.findAll(text).forEach { match ->
            val raw = match.value
            val cleaned = OcrNormalizer.cleanCandidateToken(raw)

            if (isValidFormat(cleaned)) {
                val checksumOk = verifyVerhoeff(cleaned)
                val last4 = cleaned.takeLast(4)
                val masked = "XXXX XXXX $last4"

                results.add(
                    AadhaarCandidate(
                        raw = raw,
                        normalisedDigits = cleaned,
                        maskedValue = masked,
                        charStart = match.range.first,
                        charEnd = match.range.last + 1,
                        checksumStatus = if (checksumOk) ChecksumStatus.PASSED else ChecksumStatus.FAILED
                    )
                )
            }
        }

        return results
    }

    fun isValidFormat(digits: String): Boolean {
        if (digits.length != 12) return false
        if (digits[0] == '0' || digits[0] == '1') return false
        return digits.all { it in '0'..'9' }
    }

    fun verifyVerhoeff(numStr: String): Boolean {
        if (numStr.isEmpty() || !numStr.all { it in '0'..'9' }) return false
        var c = 0
        val digits = numStr.map { it - '0' }.reversed()

        for (i in digits.indices) {
            val pIndex = i % 8
            val pVal = PERMUTATION_TABLE[pIndex][digits[i]]
            c = MULTIPLICATION_TABLE[c][pVal]
        }

        return c == 0
    }

    fun calculateVerhoeffCheckDigit(num11Str: String): Int {
        var c = 0
        val digits = num11Str.map { it - '0' }.reversed()

        for (i in digits.indices) {
            val pIndex = (i + 1) % 8
            val pVal = PERMUTATION_TABLE[pIndex][digits[i]]
            c = MULTIPLICATION_TABLE[c][pVal]
        }

        return INVERSE_TABLE[c]
    }
}

data class AadhaarCandidate(
    val raw: String,
    val normalisedDigits: String,
    val maskedValue: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus
)
