package app.m0.extract.extractor

import app.m0.extract.model.ChecksumStatus

object BankAccountExtractor {

    private val DIGIT_RUN_REGEX = Regex("\\b[0-9]{9,18}\\b")

    val ACCOUNT_LABELS = listOf(
        "a/c",
        "a/c no",
        "a/c number",
        "account no",
        "account number",
        "acct",
        "acct no",
        "savings a/c",
        "current a/c",
        "खाता",
        "खाता संख्या",
        "खाता नंबर",
        "अकाउंट",
        "अकाउंट नंबर"
    )

    fun findCandidates(text: String, hasIfscOnDocument: Boolean = false): List<BankAccountCandidate> {
        val results = mutableListOf<BankAccountCandidate>()
        val lowerText = text.lowercase()
        val labelsByLength = ACCOUNT_LABELS.sortedByDescending { it.length }

        DIGIT_RUN_REGEX.findAll(text).forEach { match ->
            val digitRun = match.value
            val startIdx = match.range.first
            val endIdx = match.range.last + 1

            // Check proximity window (up to 45 chars to the left, or previous line)
            val windowStart = (startIdx - 45).coerceAtLeast(0)
            val precedingWindow = lowerText.substring(windowStart, startIdx)

            val matchedLabel = labelsByLength
                .mapNotNull { label ->
                    val labelIndex = precedingWindow.lastIndexOf(label)
                    if (labelIndex == -1) null else label to labelIndex
                }
                .maxByOrNull { (_, labelIndex) -> labelIndex }

            if (matchedLabel != null) {
                val (label, labelIndex) = matchedLabel
                val proximityDistance = startIdx - (windowStart + labelIndex + label.length)

                val contextScore = when {
                    proximityDistance <= 20 -> 1.00
                    proximityDistance <= 40 -> 0.85
                    else -> 0.00
                }

                if (contextScore > 0.0) {
                    results.add(
                        BankAccountCandidate(
                            raw = digitRun,
                            normalised = digitRun,
                            label = label,
                            charStart = startIdx,
                            charEnd = endIdx,
                            checksumStatus = ChecksumStatus.NOT_APPLICABLE,
                            contextScore = contextScore,
                            hasIfscCorroboration = hasIfscOnDocument
                        )
                    )
                }
            }
        }

        return results
    }
}

data class BankAccountCandidate(
    val raw: String,
    val normalised: String,
    val label: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus,
    val contextScore: Double,
    val hasIfscCorroboration: Boolean
)
