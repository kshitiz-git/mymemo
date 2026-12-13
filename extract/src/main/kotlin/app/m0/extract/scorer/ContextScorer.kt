package app.m0.extract.scorer

import app.m0.extract.model.EntityType

object ContextScorer {

    private val LABEL_MAP = mapOf(
        EntityType.GSTIN to listOf("gst", "gstin", "gst no", "gst number", "gst reg", "जीएसटी", "जीएसटी नंबर"),
        EntityType.PAN to listOf("pan", "pan no", "pan card", "permanent account number", "पैन", "पैन कार्ड"),
        EntityType.AADHAAR to listOf("aadhaar", "aadhar", "uid", "आधार", "आधार कार्ड", "uidai"),
        EntityType.IFSC to listOf("ifsc", "ifsc code", "rtgs/neft", "आईएफएससी"),
        EntityType.ACCOUNT_NO to listOf("a/c", "a/c no", "account no", "account number", "acct", "खाता", "खाता संख्या", "अकाउंट")
    )

    fun scoreContext(
        fullText: String,
        charStart: Int,
        type: EntityType,
        hasCorroboratingEntity: Boolean = false
    ): Pair<Double, String?> {
        val labels = LABEL_MAP[type] ?: emptyList()
        if (labels.isEmpty()) {
            return Pair(if (hasCorroboratingEntity) 0.30 else 0.00, null)
        }

        val lowerText = fullText.lowercase()

        // 1. Check within 20 chars to the left on the same line
        val window20Start = (charStart - 20).coerceAtLeast(0)
        val text20 = lowerText.substring(window20Start, charStart)
        val lineBreak20 = text20.lastIndexOf('\n')
        val sameLineText20 = if (lineBreak20 != -1) text20.substring(lineBreak20) else text20

        labels.forEach { label ->
            if (sameLineText20.contains(label)) {
                return Pair(1.00, label.uppercase())
            }
        }

        // 2. Check within 40 chars to the left or previous line
        val window40Start = (charStart - 40).coerceAtLeast(0)
        val text40 = lowerText.substring(window40Start, charStart)
        labels.forEach { label ->
            if (text40.contains(label)) {
                return Pair(0.85, label.uppercase())
            }
        }

        // 3. Check anywhere in the text / chunk
        labels.forEach { label ->
            if (lowerText.contains(label)) {
                return Pair(0.60, label.uppercase())
            }
        }

        // 4. Corroborating entity signal
        if (hasCorroboratingEntity) {
            return Pair(0.30, null)
        }

        return Pair(0.00, null)
    }
}
