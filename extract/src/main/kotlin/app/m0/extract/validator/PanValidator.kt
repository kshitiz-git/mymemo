package app.m0.extract.validator

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.normalizer.OcrNormalizer

object PanValidator {

    private val PAN_REGEX = Regex("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b")
    private const val PAN_MASK = "AAAAANNNNA"
    private val PAN_WINDOW_REGEX = Regex(
        "(?<![A-Za-z0-9])" +
            "(?:[A-Z0-9][ -]*){5}" +
            "(?:[0-9OILSZGB][ -]*){4}" +
            "[A-Z0-9](?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE
    )

    // Valid holder types in 4th position
    private val VALID_HOLDER_TYPES = setOf('P', 'C', 'H', 'F', 'A', 'T', 'B', 'L', 'J', 'G')

    fun findCandidates(text: String): List<PanCandidate> {
        val results = mutableListOf<PanCandidate>()

        PAN_WINDOW_REGEX.findAll(text).forEach { match ->
            val raw = match.value
            val (repaired, wasRepaired) = OcrNormalizer.repairFixedFormat(raw, PAN_MASK)

            if (isValidFormat(repaired)) {
                results.add(
                    PanCandidate(
                        raw = raw,
                        normalised = repaired,
                        charStart = match.range.first,
                        charEnd = match.range.last + 1,
                        checksumStatus = ChecksumStatus.NOT_APPLICABLE,
                        wasRepaired = wasRepaired,
                        holderType = repaired[3]
                    )
                )
            }
        }

        return results
    }

    fun isValidFormat(pan: String): Boolean {
        if (pan.length != 10) return false
        if (!PAN_REGEX.matches(pan)) return false
        val holderType = pan[3]
        return holderType in VALID_HOLDER_TYPES
    }
}

data class PanCandidate(
    val raw: String,
    val normalised: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus,
    val wasRepaired: Boolean,
    val holderType: Char
)
