package app.m0.extract.extractor

object PhoneEmailExtractor {

    private val PHONE_REGEX = Regex("\\b(?:\\+?91[\\-\\s]?)?([6-9][0-9]{9})\\b")
    private val EMAIL_REGEX = Regex("\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b")

    fun findPhones(text: String): List<PhoneCandidate> {
        return PHONE_REGEX.findAll(text).map { match ->
            val raw = match.value
            val normalised = match.groupValues[1] // 10-digit clean mobile
            PhoneCandidate(
                raw = raw,
                normalised = normalised,
                charStart = match.range.first,
                charEnd = match.range.last + 1
            )
        }.toList()
    }

    fun findEmails(text: String): List<EmailCandidate> {
        return EMAIL_REGEX.findAll(text).map { match ->
            EmailCandidate(
                raw = match.value,
                normalised = match.value.lowercase(),
                charStart = match.range.first,
                charEnd = match.range.last + 1
            )
        }.toList()
    }
}

data class PhoneCandidate(
    val raw: String,
    val normalised: String,
    val charStart: Int,
    val charEnd: Int
)

data class EmailCandidate(
    val raw: String,
    val normalised: String,
    val charStart: Int,
    val charEnd: Int
)
