package app.m0.extract.normalizer

import java.text.Normalizer

object OcrNormalizer {

    data class SourceRange(
        val charStart: Int,
        val charEnd: Int
    )

    class NormalizedText internal constructor(
        val text: String,
        private val sourceStarts: IntArray,
        private val sourceEnds: IntArray,
        private val sourceLength: Int
    ) {
        fun sourceRange(normalizedStart: Int, normalizedEnd: Int): SourceRange {
            require(normalizedStart in 0..text.length) { "Start is outside normalized text" }
            require(normalizedEnd in normalizedStart..text.length) { "End is outside normalized text" }

            if (normalizedStart == normalizedEnd) {
                val sourceOffset = if (normalizedStart == text.length) {
                    sourceLength
                } else {
                    sourceStarts[normalizedStart]
                }
                return SourceRange(sourceOffset, sourceOffset)
            }

            return SourceRange(
                charStart = sourceStarts[normalizedStart],
                charEnd = sourceEnds[normalizedEnd - 1]
            )
        }
    }

    fun normalizeText(input: String): String {
        return normalizeTextWithIndexMap(input).text
    }

    /**
     * Normalizes every source code point independently and records the original
     * UTF-16 span for each normalized character. This keeps OCR matching Unicode
     * compatible while allowing extraction provenance to point at raw input text.
     */
    fun normalizeTextWithIndexMap(input: String): NormalizedText {
        val normalized = StringBuilder()
        val sourceStarts = mutableListOf<Int>()
        val sourceEnds = mutableListOf<Int>()
        var sourceIndex = 0

        while (sourceIndex < input.length) {
            val codePointLength = Character.charCount(input.codePointAt(sourceIndex))
            val sourceEnd = sourceIndex + codePointLength
            val normalizedCodePoint = Normalizer.normalize(
                input.substring(sourceIndex, sourceEnd),
                Normalizer.Form.NFKC
            )

            normalizedCodePoint.forEach { character ->
                normalized.append(if (character == '\r' || character == '\t') ' ' else character)
                sourceStarts.add(sourceIndex)
                sourceEnds.add(sourceEnd)
            }
            sourceIndex = sourceEnd
        }

        return NormalizedText(
            text = normalized.toString(),
            sourceStarts = sourceStarts.toIntArray(),
            sourceEnds = sourceEnds.toIntArray(),
            sourceLength = input.length
        )
    }

    fun cleanCandidateToken(raw: String): String {
        // Identifiers may be split by OCR spaces or hyphens. Do not remove any
        // other punctuation here: accepting dots or underscores would join text
        // that the fixed-format candidate regex intentionally did not match.
        return raw.replace(Regex("[\\s-]"), "").uppercase()
    }

    /**
     * Positional character substitution based on expected format mask:
     * 'N' = Expected digit
     * 'A' = Expected uppercase letter (never manufactured from a digit)
     * 'X' = Any alphanumeric
     */
    fun repairFixedFormat(raw: String, formatMask: String): Pair<String, Boolean> {
        val cleaned = cleanCandidateToken(raw)
        if (cleaned.length != formatMask.length) {
            return Pair(cleaned, false)
        }

        var repaired = false
        val sb = java.lang.StringBuilder()

        for (i in cleaned.indices) {
            val c = cleaned[i]
            val mask = formatMask[i]

            when (mask) {
                'N' -> {
                    if (c in '0'..'9') {
                        sb.append(c)
                    } else {
                        val digit = toDigit(c)
                        if (digit != null) {
                            sb.append(digit)
                            repaired = true
                        } else {
                            sb.append(c)
                        }
                    }
                }
                'A' -> {
                    // A digit must not be reinterpreted as a letter. The identifier
                    // remains invalid unless OCR supplied the expected letter itself.
                    sb.append(c)
                }
                '0' -> {
                    if (c == 'O') {
                        sb.append('0')
                        repaired = true
                    } else {
                        sb.append(c)
                    }
                }
                else -> sb.append(c)
            }
        }

        return Pair(sb.toString(), repaired)
    }

    private fun toDigit(c: Char): Char? = when (c) {
        'O' -> '0'
        'I', 'L', '|' -> '1'
        'Z' -> '2'
        'S' -> '5'
        'G' -> '6'
        'B' -> '8'
        else -> null
    }

}
