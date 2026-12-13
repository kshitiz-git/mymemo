package app.m0.core.data.identity

/**
 * Spots the questions this device physically cannot answer, before the model gets a chance to make
 * something up.
 *
 * Asking a 1 B model to remember it has no Internet does not work. Measured on 2026-09-04: with a
 * rule in the system prompt saying exactly that, "tell me todays weather and write a essay on cow"
 * still came back with "Today, the weather in your location is partly cloudy with a temperature of
 * 22 degrees Celsius." Before that rule existed it produced a `[Current Weather Location]`
 * placeholder instead. Both are the same failure: the model filling a gap it cannot see.
 *
 * So the gap is named for it. When one of these topics is detected, the prompt for that single turn
 * carries an explicit, first-position instruction naming the thing it must decline — which a small
 * model follows far more reliably than a general rule it read a hundred tokens earlier.
 */
object LiveDataDetector {

    /** A topic the device cannot look up, and the plain words to refuse it with. */
    data class LiveTopic(val name: String, val refusal: String)

    // A word that also names something printed in the reader's own files ("my PNR", "my score in
    // maths", "stock" in a holdings statement, a cricket club receipt) is listed only together with
    // the word that makes it live. Alone, "What is the PNR of my flight?" was refused as live travel
    // information although the ticket was in the files (phone, 2026-11-22).
    private val TOPICS: List<Pair<Regex, LiveTopic>> = listOf(
        regex("weather", "mausam", "temperature", "forecast", "raining", "barish", "humidity") to
            LiveTopic("the weather", "you cannot check the weather on this device"),
        regex("news", "khabar", "headline", "headlines", "samachar") to
            LiveTopic("the news", "you cannot check the news on this device"),
        regex(
            "stock price", "stock market", "share price", "share market", "sensex", "nifty", "bitcoin",
            "crypto price", "exchange rate", "gold rate", "petrol price", "diesel price"
        ) to
            LiveTopic("live prices", "you cannot check live prices on this device"),
        regex(
            "live score", "match score", "cricket score", "cricket match", "ipl", "scorecard",
            "who won the match", "match result"
        ) to
            LiveTopic("live scores", "you cannot check live scores on this device"),
        regex("traffic", "flight status", "train status", "pnr status", "running status", "live train") to
            LiveTopic("live travel information", "you cannot check live travel information here"),
        regex(
            "what time is it", "current time", "time right now", "abhi kitne baje",
            "today's date", "todays date", "aaj ki tareekh", "what is the date"
        ) to
            LiveTopic("the current time or date", "you have no reliable clock or calendar to read")
    )

    /**
     * Topics in this message that the device cannot answer. Empty for the overwhelming majority of
     * messages, which is what keeps this cheap enough to run on every turn.
     */
    fun detect(message: String): List<LiveTopic> {
        val lower = message.lowercase()
        return TOPICS.mapNotNull { (pattern, topic) ->
            topic.takeIf { pattern.containsMatchIn(lower) }
        }.distinctBy(LiveTopic::name)
    }

    /**
     * True when the message is *only* about live data, so there is nothing left for the model to
     * answer and the reply can be produced instantly without loading anything.
     */
    fun isOnlyLiveData(message: String, topics: List<LiveTopic>): Boolean {
        if (topics.isEmpty()) return false
        // Remove the words that triggered the detection, then see what is left. "aaj ka mausam
        // kaisa hai" leaves nothing and can be answered instantly; "tell me todays weather and
        // write a essay on cow" leaves write/essay/cow, which is a real request that still needs
        // the model — so only the weather part is declined, inside a normal answer.
        var remainder = message.lowercase()
        TOPICS.forEach { (pattern, _) -> remainder = pattern.replace(remainder, " ") }
        val leftover = remainder
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 2 && it !in CARRIER_WORDS }
        return leftover.size <= MAX_LEFTOVER_WORDS
    }

    /**
     * The part of the message that is still answerable, with the impossible clause removed, or null
     * when nothing is left.
     *
     * Telling the model not to answer something does not work at this size. Measured twice on
     * 2026-09-04 and 2026-09-05: with the rule in the system prompt, and then again with an
     * explicit first-position instruction naming the weather, Gemma 3 1B still opened with "The sun
     * is shining brightly today… around 25 degrees Celsius". The reliable move is not a stronger
     * instruction — it is to stop showing the model a question it cannot answer. The refusal is
     * written by [refusalSentence] and the model only ever sees what is left.
     */
    fun answerableRemainder(message: String): String? {
        val clauses = message.split(CLAUSE_SPLIT)
            .map(String::trim)
            .filter(String::isNotEmpty)
        val keep = clauses.filter { clause -> detect(clause).isEmpty() }
        if (keep.isEmpty()) return null
        val remainder = keep.joinToString(", ")
        // A fragment like "and" or "also" is not a question; require something substantial.
        val words = remainder.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }
        return remainder.takeIf { words.size >= MIN_REMAINDER_WORDS }
    }

    fun refusalSentence(topics: List<LiveTopic>, assistantName: String): String {
        val what = when (topics.size) {
            1 -> topics.first().name
            2 -> "${topics[0].name} and ${topics[1].name}"
            else -> topics.dropLast(1).joinToString(", ") { it.name } + " and " + topics.last().name
        }
        return "I can't check $what — $assistantName runs entirely on your phone with no Internet " +
            "access, so I have no way to look that up. Ask me anything else and I'm right here."
    }

    /** The instruction placed at the very top of the prompt for a turn that mentions live data. */
    fun promptInstruction(topics: List<LiveTopic>): String = buildString {
        appendLine("THIS MESSAGE ASKS FOR SOMETHING YOU CANNOT KNOW.")
        topics.forEach { appendLine("- Regarding ${it.name}: ${it.refusal}.") }
        appendLine(
            "Open your reply by saying you cannot check that, in one short sentence, using no " +
                "numbers and no placeholders. Do not invent a value. Then answer whatever else " +
                "the message asks, in full."
        )
    }

    private fun regex(vararg terms: String) = Regex(
        terms.joinToString("|") { "\\b" + Regex.escape(it) + "\\b" },
        RegexOption.IGNORE_CASE
    )

    /** One stray word is still "just the weather"; two or more is a second request. */
    private const val MAX_LEFTOVER_WORDS = 1

    private const val MIN_REMAINDER_WORDS = 2

    /** Where one request ends and the next begins, in the ways people actually write. */
    private val CLAUSE_SPLIT = Regex(
        "\\s+and\\s+also\\s+|\\s+and\\s+|\\s+aur\\s+|\\s+also\\s+|\\s+plus\\s+|[;\\n]|,\\s+(?=then\\s+)|\\.\\s+",
        RegexOption.IGNORE_CASE
    )

    /** Words that carry no topic of their own, so they do not make a message "about" something else. */
    private val CARRIER_WORDS = setOf(
        "the", "what", "whats", "what's", "tell", "give", "show", "about", "today", "todays",
        "today's", "now", "current", "please", "can", "you", "how", "and", "for", "aaj", "abhi",
        "batao", "bata", "kya", "hai", "mujhe", "kaisa", "kaisi"
    )
}
