"""One-off patch (2026-11-27): English-only answers, retire the Hinglish preset, migrate old identities."""
from pathlib import Path

BS = chr(92)
p = Path("core/data/src/main/java/app/m0/core/data/identity/IdentityManager.kt")
s = p.read_bytes().decode("utf-8")


def rep(a, b):
    global s
    assert s.count(a) == 1, a[:70]
    s = s.replace(a, b)


rep('            "5. Reply in the language the user wrote in. Hinglish gets Hinglish.' + BS + 'n" +\n',
    '            "5. Always reply in English, even when the user writes in Hinglish or Hindi. Copy " +\n'
    '            "names, numbers and identifiers exactly as they appear in the SOURCES.' + BS + 'n" +\n')

rep('''        const val PRESET_HINGLISH =
            "Hinglish mein baat karo''', '''        /**
         * Retired 2026-11-27: the app answers in English only. Kept so that an identity saved with
         * this preset loads as the default instead of overriding house rule 5.
         */
        const val LEGACY_PRESET_HINGLISH =
            "Hinglish mein baat karo''')

rep('''        const val PRESET_DETAILED =''', '''        /** The app's name before 2026-11-27; a saved identity still carrying it loads as [DEFAULT_NAME]. */
        const val LEGACY_NAME = "M0"

        const val PRESET_DETAILED =''')

rep('''            "Hinglish" to PRESET_HINGLISH,
''', '')

rep('''                val json = JSONObject(identityFile.readText(Charsets.UTF_8))
                AssistantIdentity(''', '''                val json = JSONObject(identityFile.readText(Charsets.UTF_8))
                val stored = AssistantIdentity(''')

rep('''                    updatedAt = json.optLong("updatedAt", System.currentTimeMillis())
                )
            } else {''', '''                    updatedAt = json.optLong("updatedAt", System.currentTimeMillis())
                )
                migrateLegacy(stored).also { if (it != stored) saveToFile(it) }
            } else {''')

rep('''class IdentityManager(private val context: Context) {
''', '''/**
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
''')
p.write_bytes(s.encode("utf-8"))
print("patched", p)
