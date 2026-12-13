package app.m0.intelligence.router

import app.m0.intelligence.model.QueryRoute
import app.m0.intelligence.model.RouterDecision
import java.text.Normalizer

/** Deterministic local router. It does not load an LLM. */
object QueryRouter {

    private val qualifierHistory = setOf(
        "old", "previous", "earlier", "purana", "pehle",
        "\u092a\u093f\u091b\u0932\u093e", "\u092a\u0941\u0930\u093e\u0928\u093e"
    )
    private val qualifierLocation = setOf(
        "which", "where", "file", "document", "show", "open", "certificate", "policy",
        "kaunsa", "kahan", "dikhao", "kholo",
        "\u092b\u093e\u0907\u0932", "\u0926\u0938\u094d\u0924\u093e\u0935\u0947\u091c", "\u0915\u0939\u093e\u0901"
    )
    private val qualifierSet = setOf(
        "all", "every", "everything", "list", "sab", "saara",
        "\u0938\u092c", "\u0938\u093e\u0930\u0947", "\u0938\u0942\u091a\u0940"
    )

    private val amountWords = setOf(
        "balance", "amount", "total", "outstanding", "much", "kitna", "kitni", "kitne",
        "कितना", "कितनी", "कितने", "राशि", "बैलेंस"
    )

    private val otherPersonWords = setOf(
        "wife", "husband", "spouse", "father", "dad", "papa", "mother", "mom", "mum", "mummy", "maa",
        "son", "daughter", "brother", "sister", "bhai", "behen", "behan", "didi", "patni", "biwi", "pati",
        "beta", "beti", "pita", "pitaji", "mata", "mataji",
        "पत्नी", "पति", "पिता", "पिताजी", "पापा", "माता", "माँ", "मां", "मम्मी", "बेटा", "बेटी", "भाई", "बहन", "दीदी"
    ).mapTo(HashSet()) { Normalizer.normalize(it, Normalizer.Form.NFKC).lowercase() }

    private val builtInAliases = mapOf(
        "gst" to "GSTIN",
        "gstin" to "GSTIN",
        "gst number" to "GSTIN",
        "\u091c\u0940\u090f\u0938\u091f\u0940" to "GSTIN",
        "\u091c\u0940\u090f\u0938\u091f\u0940 \u0928\u0902\u092c\u0930" to "GSTIN",
        "pan" to "PAN",
        "pan card" to "PAN",
        "pan number" to "PAN",
        "pan no" to "PAN",
        "\u092a\u0948\u0928" to "PAN",
        "\u092a\u0948\u0928 \u0915\u093e\u0930\u094d\u0921" to "PAN",
        "aadhaar" to "AADHAAR",
        "aadhar" to "AADHAAR",
        "uid" to "AADHAAR",
        "\u0906\u0927\u093e\u0930" to "AADHAAR",
        "\u0906\u0927\u093e\u0930 \u0915\u093e\u0930\u094d\u0921" to "AADHAAR",
        "ifsc" to "IFSC",
        "ifsc code" to "IFSC",
        "\u0906\u0908\u090f\u092b\u090f\u0938\u0938\u0940" to "IFSC",
        "account" to "ACCOUNT_NO",
        "account number" to "ACCOUNT_NO",
        "account no" to "ACCOUNT_NO",
        "a/c" to "ACCOUNT_NO",
        "acct" to "ACCOUNT_NO",
        "khata" to "ACCOUNT_NO",
        "\u0916\u093e\u0924\u093e" to "ACCOUNT_NO",
        "\u0916\u093e\u0924\u093e \u0928\u0902\u092c\u0930" to "ACCOUNT_NO",
        "upi" to "QR",
        "qr" to "QR",
        "upi qr" to "QR",
        "scan code" to "QR"
    )

    fun routeQuery(rawQuery: String, dynamicAliases: Map<String, String> = emptyMap()): RouterDecision {
        val clean = normalizeQuery(rawQuery)
        // Database aliases deliberately win over a bundled alias. This lets a future migration
        // correct a type without waiting for an app release.
        val aliases = builtInAliases + dynamicAliases
            .mapKeys { (alias, _) -> normalizeQuery(alias) }
            .filterKeys { it.isNotBlank() }

        val words = clean.split(' ').filter(String::isNotBlank)
        val qualifiers = buildList {
            if (words.any { it in qualifierHistory }) add("history")
            if (words.any { it in qualifierLocation }) add("location")
            if (words.any { it in qualifierSet }) add("set")
        }

        val matchedAlias = aliases.keys
            .sortedByDescending { it.length }
            .firstOrNull { alias -> clean.containsAlias(alias) }

        // An identifier word in a question about an amount ("PPF account mein kitna balance hai",
        // "GST kitna laga") does not ask for the identifier: it answered the account number.
        val asksAmount = words.any { it in amountWords }
        // "What is my wife's PAN" is not "what is my PAN": the identifier table does not know whose
        // card a number came from, so the exact route answered with the user's own PAN
        // (EVAL_GOLDEN_SET.md hard gate). Such a question goes to search, which reads the holder's name.
        val namesAnotherPerson = words.any { it in otherPersonWords }
        val route = when {
            matchedAlias != null && qualifiers.isEmpty() && !asksAmount && !namesAnotherPerson -> QueryRoute.EXACT
            // A provenance/collection request can name a document topic rather than a typed
            // entity (for example, "where is my insurance policy?"). It stays local lookup.
            qualifiers.isNotEmpty() -> QueryRoute.LOOKUP
            else -> QueryRoute.VAGUE
        }

        return RouterDecision(
            route = route,
            matchedAlias = matchedAlias,
            entityType = matchedAlias?.let(aliases::get),
            qualifiers = qualifiers,
            cleanQuery = clean
        )
    }

    private fun normalizeQuery(query: String): String = Normalizer.normalize(query, Normalizer.Form.NFKC)
        .lowercase()
        .replace('\u0964', ' ')
        .replace(Regex("[?!.,:;\"'()\\[\\]{}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Phrase matching avoids Java's inconsistent word-boundary behaviour with Devanagari input.
     * Both the query and aliases have already been NFKC-normalised and whitespace-collapsed.
     */
    private fun String.containsAlias(alias: String): Boolean {
        if (this == alias) return true
        val queryTokens = split(' ').filter(String::isNotBlank)
        val aliasTokens = alias.split(' ').filter(String::isNotBlank)
        if (aliasTokens.isEmpty() || aliasTokens.size > queryTokens.size) return false
        return queryTokens.windowed(aliasTokens.size).any { it == aliasTokens }
    }
}
