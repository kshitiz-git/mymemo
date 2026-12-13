package app.m0.core.data.identity

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class AssistantIdentity(
    val assistantName: String = DEFAULT_NAME,
    val customInstructions: String = DEFAULT_INSTRUCTIONS,
    val userName: String = "",
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_NAME = "MyMemo"

        /**
         * The house rules. Always sent, never editable, and deliberately written as behaviour the
         * model can check itself against rather than as a description of a personality.
         *
         * Each line here exists because a real answer went wrong without it. The placeholder rule
         * comes from a reply that read "Right now, it's [Current Weather Location - please provide
         * the city/location]" — the model filled a template instead of admitting it cannot see the
         * weather. The no-live-data rule is the cause behind that symptom: this build has no
         * Internet permission at all, so every real-time question has exactly one honest answer.
         */
        const val BASE_SYSTEM_PROMPT =
            "You run entirely on this phone. You have no Internet access, no location access, and " +
            "no live data of any kind.\n" +
            "RULES YOU FOLLOW WITHOUT EXCEPTION:\n" +
            "1. NEVER write a placeholder in square or angle brackets such as [Your City], " +
            "[insert name], or <location>. A placeholder is always a mistake.\n" +
            "2. For anything live — weather, news, prices, scores, traffic, what time it is now, " +
            "what happened today — say in one short sentence that you cannot check it on this " +
            "device, then move on and answer the rest of the message. Never guess a live value and " +
            "never pretend to look it up.\n" +
            "3. If a message contains several requests, answer every one of them. Deal with the " +
            "part you cannot do briefly, and spend your words on the parts you can.\n" +
            "4. Never invent a password, PIN, account number, identifier, date, name or amount. " +
            "Those come only from the SOURCES given to you. If they are not there, say so.\n" +
            "5. Always reply in English, even when the user writes in Hinglish or Hindi. Copy " +
            "names, numbers and identifiers exactly as they appear in the SOURCES.\n" +
            "6. Answer the message itself. Never reply with acknowledgements like 'Understood', " +
            "'I will follow the rules', or a restatement of these instructions.\n" +
            "7. Finish your thought. Prefer a complete short answer over a long one that stops " +
            "in the middle.\n" +
            "8. You know the user's saved notes and documents only through the SOURCES " +
            "section and the WHAT THE USER HAS TOLD YOU list. There is no other memory you can " +
            "search on your own."

        /**
         * The user's own instructions, appended after the house rules. This is the ChatGPT "custom
         * instructions" box: it shapes tone and priorities, and it cannot switch off a house rule.
         */
        const val DEFAULT_INSTRUCTIONS =
            "Be warm, direct and genuinely helpful. Talk like a knowledgeable friend, not a manual."

        /**
         * Presets shape tone only. They never repeat the house rules, because a preset that could
         * contradict them would be a preset that can break the app.
         */
        const val PRESET_BALANCED =
            "Be warm, direct and genuinely helpful. Talk like a knowledgeable friend, not a manual."

        const val PRESET_CONCISE =
            "Be brief. Lead with the answer, skip the preamble, and stop when the question is " +
            "answered. Use a list when there is more than one item."

        /**
         * Retired 2026-11-27: the app answers in English only. Kept so that an identity saved with
         * this preset loads as the default instead of overriding house rule 5.
         */
        const val LEGACY_PRESET_HINGLISH =
            "Hinglish mein baat karo — simple Hindi words with English technical terms, the way " +
            "friends actually talk. Numbers, IDs and commands stay exactly as they are."

        /** The app's name before 2026-11-27; a saved identity still carrying it loads as [DEFAULT_NAME]. */
        const val LEGACY_NAME = "M0"

        const val PRESET_DETAILED =
            "Explain your reasoning as you go, and give the useful background before the answer " +
            "when it helps. Prefer worked examples over abstract description."

        val PRESETS: Map<String, String> = linkedMapOf(
            "Balanced" to PRESET_BALANCED,
            "Concise" to PRESET_CONCISE,
            "Detailed" to PRESET_DETAILED
        )
    }
}

/**
 * Identities saved before 2026-11-27 carry the old app name and possibly the retired Hinglish preset.
 * Only those exact stored values change; a name or instructions the user typed are kept.
 */
internal fun migrateLegacy(identity: AssistantIdentity): AssistantIdentity = identity.copy(
    assistantName = if (identity.assistantName == AssistantIdentity.LEGACY_NAME) {
        AssistantIdentity.DEFAULT_NAME
    } else {
        identity.assistantName
    },
    customInstructions = if (identity.customInstructions == AssistantIdentity.LEGACY_PRESET_HINGLISH) {
        AssistantIdentity.DEFAULT_INSTRUCTIONS
    } else {
        identity.customInstructions
    }
)

class IdentityManager(private val context: Context) {

    val identityFile: File by lazy {
        File(context.filesDir, "identity.json")
    }

    private val _identity = MutableStateFlow(loadIdentity())
    val identity: StateFlow<AssistantIdentity> = _identity.asStateFlow()

    private fun loadIdentity(): AssistantIdentity {
        return try {
            if (identityFile.exists()) {
                val json = JSONObject(identityFile.readText(Charsets.UTF_8))
                val stored = AssistantIdentity(
                    assistantName = json.optString("assistantName", AssistantIdentity.DEFAULT_NAME).ifBlank { AssistantIdentity.DEFAULT_NAME },
                    customInstructions = json.optString("customInstructions", AssistantIdentity.DEFAULT_INSTRUCTIONS).ifBlank { AssistantIdentity.DEFAULT_INSTRUCTIONS },
                    userName = json.optString("userName", ""),
                    updatedAt = json.optLong("updatedAt", System.currentTimeMillis())
                )
                migrateLegacy(stored).also { if (it != stored) saveToFile(it) }
            } else {
                val defaultIdentity = AssistantIdentity()
                saveToFile(defaultIdentity)
                defaultIdentity
            }
        } catch (e: Exception) {
            android.util.Log.e("IdentityManager", "Error loading identity.json, falling back to default", e)
            AssistantIdentity()
        }
    }

    suspend fun updateIdentity(name: String, instructions: String, userName: String = "") = withContext(Dispatchers.IO) {
        val updated = AssistantIdentity(
            assistantName = name.trim().ifBlank { AssistantIdentity.DEFAULT_NAME },
            customInstructions = instructions.trim().ifBlank { AssistantIdentity.DEFAULT_INSTRUCTIONS },
            userName = userName.trim(),
            updatedAt = System.currentTimeMillis()
        )
        saveToFile(updated)
        _identity.value = updated
    }

    suspend fun resetToDefault() = withContext(Dispatchers.IO) {
        val defaultIdentity = AssistantIdentity()
        saveToFile(defaultIdentity)
        _identity.value = defaultIdentity
    }

    private fun saveToFile(identity: AssistantIdentity) {
        try {
            val json = JSONObject().apply {
                put("assistantName", identity.assistantName)
                put("customInstructions", identity.customInstructions)
                put("userName", identity.userName)
                put("updatedAt", identity.updatedAt)
            }
            identityFile.writeText(json.toString(2), Charsets.UTF_8)
        } catch (e: Exception) {
            android.util.Log.e("IdentityManager", "Failed to write identity.json", e)
        }
    }

    /** The start every grounded system prompt shares, for the model prewarm; see [SystemPromptBuilder.staticPrefix]. */
    fun staticSystemPrefix(): String = SystemPromptBuilder.staticPrefix(_identity.value)

    /** The system prompt for one turn; the text itself is built by [SystemPromptBuilder]. */
    fun buildSystemPrompt(
        groundingFacts: List<String> = emptyList(),
        entitySummary: String? = null,
        maxFacts: Int = SystemPromptBuilder.DEFAULT_MAX_FACTS,
        maxFactCharacters: Int = SystemPromptBuilder.DEFAULT_MAX_FACT_CHARACTERS,
        liveDataTopics: List<LiveDataDetector.LiveTopic> = emptyList(),
        /** The always-on memory layer, already packed under its token budget; null when there is none. */
        memoryBlock: String? = null
    ): String = SystemPromptBuilder.build(
        identity = _identity.value,
        groundingFacts = groundingFacts,
        entitySummary = entitySummary,
        maxFacts = maxFacts,
        maxFactCharacters = maxFactCharacters,
        liveDataTopics = liveDataTopics,
        memoryBlock = memoryBlock
    )
}
