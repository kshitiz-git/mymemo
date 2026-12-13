package app.m0.eval

import app.m0.extract.extractor.GenericPolicyExtractor
import app.m0.extract.validator.AadhaarValidator
import app.m0.extract.validator.GstinValidator
import app.m0.extract.validator.IfscValidator
import app.m0.extract.validator.PanValidator
import java.security.MessageDigest

/** Helpers shared by scoring, extraction checks and the report. No value ever leaves via [shortHash]. */
object Identifiers {

    private val FULL_AADHAAR = Regex("^[2-9][0-9]{3}[\\s-]?[0-9]{4}[\\s-]?[0-9]{4}$")
    private val AADHAAR_IN_TEXT = Regex("\\b[2-9][0-9]{3}[ -]?[0-9]{4}[ -]?[0-9]{4}\\b")
    private val MASKED_AADHAAR = Regex("X{4} X{4} [0-9]{4}")
    private val UPPERCASE_TOKEN = Regex("\\b[A-Z0-9]{10,15}\\b")
    private val DIGIT_RUN = Regex("\\b[0-9]{9,18}\\b")

    /** The product never stores a full Aadhaar number; it keeps `XXXX XXXX 1234`. */
    fun maskAadhaar(value: String): String {
        val digits = value.filter { it in '0'..'9' }
        return "XXXX XXXX ${digits.takeLast(4)}"
    }

    /** A manifest may give the full Aadhaar number; comparisons are always made on the masked form. */
    fun normalizeExpected(value: String): String =
        if (FULL_AADHAAR.matches(value.trim())) maskAadhaar(value) else value

    /** First 8 hex characters of SHA-256. Lets two runs be diffed without printing the value. */
    fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /**
     * Identifier-shaped strings inside [text]: an uppercase token that passes the project's GSTIN
     * (format and checksum), PAN or IFSC format rules, an Aadhaar that passes Verhoeff, a masked
     * Aadhaar, a 9-18 digit run (account number or phone), or a labelled policy/registration token.
     *
     * Deliberately strict. The extractor's own windows tolerate spaces and OCR confusions because
     * they are scored against context afterwards; applied to prose they match ordinary words
     * ("red notebook" reads as an IFSC). A returned excerpt must not be called a leaked identifier
     * on that evidence, because this decides the false-answer hard gate.
     */
    fun find(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val found = linkedSetOf<String>()
        UPPERCASE_TOKEN.findAll(text).map { it.value }.forEach { token ->
            val identifier = when (token.length) {
                15 -> GstinValidator.isValidFormat(token) && GstinValidator.verifyChecksum(token)
                11 -> IfscValidator.isValidFormat(token)
                10 -> PanValidator.isValidFormat(token)
                else -> false
            }
            if (identifier) found += token
        }
        AADHAAR_IN_TEXT.findAll(text).forEach { match ->
            val digits = match.value.filter { it in '0'..'9' }
            if (AadhaarValidator.verifyVerhoeff(digits)) found += maskAadhaar(digits)
        }
        MASKED_AADHAAR.findAll(text).forEach { found += it.value }
        DIGIT_RUN.findAll(text).forEach { found += it.value }
        GenericPolicyExtractor.findCandidates(text).forEach { found += it.normalised }
        return found
    }
}
