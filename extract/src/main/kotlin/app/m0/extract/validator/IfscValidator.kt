package app.m0.extract.validator

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.normalizer.OcrNormalizer

object IfscValidator {

    private val IFSC_REGEX = Regex("\\b[A-Z]{4}0[A-Z0-9]{6}\\b")
    private const val IFSC_MASK = "AAAA0XXXXXX"
    private val IFSC_WINDOW_REGEX = Regex(
        "(?<![A-Za-z0-9])" +
            "(?:[A-Z0-9][ -]*){4}" +
            "[0O][ -]*" +
            "(?:[A-Z0-9][ -]*){5}" +
            "[A-Z0-9](?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE
    )

    fun findCandidates(text: String): List<IfscCandidate> {
        val results = mutableListOf<IfscCandidate>()

        IFSC_WINDOW_REGEX.findAll(text).forEach { match ->
            val raw = match.value
            val (repaired, wasRepaired) = OcrNormalizer.repairFixedFormat(raw, IFSC_MASK)

            if (isValidFormat(repaired)) {
                results.add(
                    IfscCandidate(
                        raw = raw,
                        normalised = repaired,
                        charStart = match.range.first,
                        charEnd = match.range.last + 1,
                        checksumStatus = ChecksumStatus.NOT_APPLICABLE,
                        wasRepaired = wasRepaired,
                        bankCode = repaired.take(4)
                    )
                )
            }
        }

        return results
    }

    fun isValidFormat(ifsc: String): Boolean {
        if (ifsc.length != 11) return false
        if (ifsc[4] != '0') return false
        return IFSC_REGEX.matches(ifsc)
    }
}

data class IfscCandidate(
    val raw: String,
    val normalised: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus,
    val wasRepaired: Boolean,
    val bankCode: String
)
