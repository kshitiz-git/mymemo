package app.m0.extract.extractor

import app.m0.extract.model.ChecksumStatus

object GenericPolicyExtractor {

    val POLICY_LABELS = listOf(
        "policy no", "policy number", "policy #",
        "cin", "corporate identity number",
        "reg no", "registration no", "registration number",
        "licence no", "license no", "dl no", "driving licence no",
        "consumer id", "consumer no", "consumer number",
        "membership no", "member id"
    )

    fun findCandidates(text: String): List<GenericPolicyCandidate> {
        val results = mutableListOf<GenericPolicyCandidate>()
        val lowerText = text.lowercase()

        POLICY_LABELS.forEach { label ->
            var searchFrom = 0
            while (searchFrom < lowerText.length) {
                val labelIdx = lowerText.indexOf(label, searchFrom)
                if (labelIdx == -1) break

                val afterLabel = text.substring((labelIdx + label.length).coerceAtMost(text.length))
                // Look for separator (:, -, whitespace) followed by an alphanumeric token of length 4..30
                val match = Regex("^[\\s:\\-–#=]+([A-Za-z0-9\\-\\/]{4,30})").find(afterLabel)

                if (match != null) {
                    val rawVal = match.groupValues[1]
                    val start = labelIdx + label.length + match.groups[1]!!.range.first
                    val end = start + rawVal.length

                    results.add(
                        GenericPolicyCandidate(
                            raw = rawVal,
                            normalised = rawVal.trim().uppercase(),
                            label = label.uppercase(),
                            charStart = start,
                            charEnd = end,
                            checksumStatus = ChecksumStatus.NOT_APPLICABLE
                        )
                    )
                }

                searchFrom = labelIdx + label.length + 1
            }
        }

        return results
    }
}

data class GenericPolicyCandidate(
    val raw: String,
    val normalised: String,
    val label: String,
    val charStart: Int,
    val charEnd: Int,
    val checksumStatus: ChecksumStatus
)
