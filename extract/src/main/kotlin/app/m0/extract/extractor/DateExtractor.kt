package app.m0.extract.extractor

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

object DateExtractor {

    private val DMY_REGEX = Regex(
        "\\b([0-3]?[0-9])[\\/\\-.]([0-1]?[0-9])[\\/\\-.](20[0-9]{2}|19[0-9]{2})\\b"
    )
    private val ISO_DATE_REGEX = Regex(
        "\\b(20[0-9]{2}|19[0-9]{2})-([0-1]?[0-9])-([0-3]?[0-9])\\b"
    )
    private val MONTH_PATTERN = "Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?"
    private val DAY_MONTH_NAME_REGEX = Regex(
        "\\b([0-3]?[0-9])\\s+($MONTH_PATTERN)\\s+(20[0-9]{2}|19[0-9]{2})\\b",
        RegexOption.IGNORE_CASE
    )
    private val MONTH_DAY_NAME_REGEX = Regex(
        "\\b($MONTH_PATTERN)\\s+([0-3]?[0-9]),?\\s+(20[0-9]{2}|19[0-9]{2})\\b",
        RegexOption.IGNORE_CASE
    )

    private val MONTH_MAP = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12
    )

    fun findCandidates(text: String): List<DateCandidate> {
        val results = mutableListOf<DateCandidate>()

        // 1. DD/MM/YYYY, DD-MM-YYYY, or DD.MM.YYYY (day-first by default)
        DMY_REGEX.findAll(text).forEach { match ->
            val p1 = match.groupValues[1].toIntOrNull() ?: 0
            val p2 = match.groupValues[2].toIntOrNull() ?: 0
            val year = match.groupValues[3].toIntOrNull() ?: 0

            var day = p1
            var month = p2
            var isAmbiguous = false

            if (p1 <= 12 && p2 <= 12 && p1 != p2) {
                // Day-first preference for India
                day = p1
                month = p2
                isAmbiguous = true
            } else if (p1 > 12 && p2 <= 12) {
                day = p1
                month = p2
            } else if (p2 > 12 && p1 <= 12) {
                day = p2
                month = p1
            }

            if (isValidDate(year, month, day)) {
                val epochMs = LocalDate.of(year, month, day)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()

                val formatted = String.format(Locale.ROOT, "%02d/%02d/%04d", day, month, year)
                val alternateFormatted = if (isAmbiguous) {
                    String.format(Locale.ROOT, "%02d/%02d/%04d", p2, p1, year)
                } else {
                    null
                }
                val alternateEpochMs = if (isAmbiguous) {
                    LocalDate.of(year, p1, p2)
                        .atStartOfDay(ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli()
                } else {
                    null
                }
                results.add(
                    DateCandidate(
                        raw = match.value,
                        formatted = formatted,
                        epochMs = epochMs,
                        charStart = match.range.first,
                        charEnd = match.range.last + 1,
                        isAmbiguous = isAmbiguous,
                        alternateFormatted = alternateFormatted,
                        alternateEpochMs = alternateEpochMs
                    )
                )
            }
        }

        // 2. ISO YYYY-MM-DD
        ISO_DATE_REGEX.findAll(text).forEach { match ->
            addCandidate(
                results = results,
                raw = match.value,
                year = match.groupValues[1].toIntOrNull() ?: 0,
                month = match.groupValues[2].toIntOrNull() ?: 0,
                day = match.groupValues[3].toIntOrNull() ?: 0,
                charStart = match.range.first,
                charEnd = match.range.last + 1,
                isAmbiguous = false,
                useMonthNameFormat = false
            )
        }

        // 3. DD Mon YYYY (e.g. 12 Mar 2026)
        DAY_MONTH_NAME_REGEX.findAll(text).forEach { match ->
            addCandidate(
                results = results,
                raw = match.value,
                year = match.groupValues[3].toIntOrNull() ?: 0,
                month = monthNumber(match.groupValues[2]),
                day = match.groupValues[1].toIntOrNull() ?: 0,
                charStart = match.range.first,
                charEnd = match.range.last + 1,
                isAmbiguous = false,
                useMonthNameFormat = true
            )
        }

        // 4. Mon DD, YYYY (e.g. Mar 12, 2026)
        MONTH_DAY_NAME_REGEX.findAll(text).forEach { match ->
            addCandidate(
                results = results,
                raw = match.value,
                year = match.groupValues[3].toIntOrNull() ?: 0,
                month = monthNumber(match.groupValues[1]),
                day = match.groupValues[2].toIntOrNull() ?: 0,
                charStart = match.range.first,
                charEnd = match.range.last + 1,
                isAmbiguous = false,
                useMonthNameFormat = true
            )
        }

        return results.sortedBy { it.charStart }
    }

    private fun addCandidate(
        results: MutableList<DateCandidate>,
        raw: String,
        year: Int,
        month: Int,
        day: Int,
        charStart: Int,
        charEnd: Int,
        isAmbiguous: Boolean,
        useMonthNameFormat: Boolean
    ) {
        if (!isValidDate(year, month, day)) return

        val epochMs = LocalDate.of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
        val formatted = if (useMonthNameFormat) {
            String.format(Locale.ROOT, "%02d %s %04d", day, monthAbbreviation(month), year)
        } else {
            String.format(Locale.ROOT, "%02d/%02d/%04d", day, month, year)
        }

        results.add(
            DateCandidate(
                raw = raw,
                formatted = formatted,
                epochMs = epochMs,
                charStart = charStart,
                charEnd = charEnd,
                isAmbiguous = isAmbiguous
            )
        )
    }

    private fun monthNumber(word: String): Int = MONTH_MAP[word.lowercase(Locale.ROOT).take(3)] ?: 0

    private fun monthAbbreviation(month: Int): String = when (month) {
        1 -> "Jan"
        2 -> "Feb"
        3 -> "Mar"
        4 -> "Apr"
        5 -> "May"
        6 -> "Jun"
        7 -> "Jul"
        8 -> "Aug"
        9 -> "Sep"
        10 -> "Oct"
        11 -> "Nov"
        12 -> "Dec"
        else -> error("Month must be between 1 and 12")
    }

    private fun isValidDate(year: Int, month: Int, day: Int): Boolean {
        if (year !in 1900..2100) return false
        if (month !in 1..12) return false
        if (day !in 1..31) return false
        return try {
            LocalDate.of(year, month, day)
            true
        } catch (e: Exception) {
            false
        }
    }
}

data class DateCandidate(
    val raw: String,
    val formatted: String,
    val epochMs: Long,
    val charStart: Int,
    val charEnd: Int,
    val isAmbiguous: Boolean,
    val alternateFormatted: String? = null,
    val alternateEpochMs: Long? = null
)
