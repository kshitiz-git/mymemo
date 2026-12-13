package app.m0.data

import android.database.sqlite.SQLiteDatabase
import app.m0.core.data.memory.MemoryRuleExtractor

/**
 * Whether the user has already told M0 their own name, which decides what "what is my name" is
 * answered from. A name the user stated (a memory such as "my name is Ravi", or the name in
 * Settings) always wins over a "Name" printed in some file: that file may be a rental agreement
 * naming the landlord, or a form filled in for someone else.
 */
internal sealed interface StatedName {
    /** Nothing was told. A name printed in the user's files may answer. */
    data object None : StatedName

    /**
     * Something about the user's name is saved but cannot be read as one name (a note edited in the
     * Memory tab, a longer sentence). The files are not consulted either; the question goes the
     * normal way, to the model, which sees the always-on memory.
     */
    data object Unclear : StatedName

    /** The name the user told M0. */
    data class Stated(val name: String) : StatedName
}

/** The columns of a saved memory that decide [StatedName]; read by [StatedNames.read], newest first. */
internal data class NameNote(
    val text: String,
    val subject: String?,
    val predicate: String?,
    val objectText: String?
)

internal object StatedNames {

    /** Reads the notes that could state a name, newest first, and decides. [profileName] is Settings' name. */
    fun resolve(db: SQLiteDatabase, profileName: String?): StatedName = decide(read(db), profileName)

    /**
     * [notes] newest first. The newest note that speaks about the user's name decides, because a
     * later "my name is Sam" supersedes an earlier "my name is Ravi". Settings' name is the last
     * resort: it is what the model is told when no memory says otherwise.
     */
    fun decide(notes: List<NameNote>, profileName: String?): StatedName {
        for (note in notes) {
            if (note.subject == MemoryRuleExtractor.SUBJECT_USER && note.predicate == MemoryRuleExtractor.PREDICATE_NAME) {
                val name = note.objectText?.trim().orEmpty()
                // An edit in the Memory tab changes the text but not the typed columns, so the column
                // is trusted only while the text still holds it.
                return if (name.isNotEmpty() && note.text.contains(name, ignoreCase = true)) {
                    StatedName.Stated(name)
                } else {
                    StatedName.Unclear
                }
            }
            val rule = MemoryRuleExtractor.extract(note.text)
            if (rule != null && rule.subject == MemoryRuleExtractor.SUBJECT_USER &&
                rule.predicate == MemoryRuleExtractor.PREDICATE_NAME
            ) {
                return StatedName.Stated(rule.objectText)
            }
            if (OWN_NAME.containsMatchIn(note.text)) return StatedName.Unclear
        }
        val profile = profileName?.trim().orEmpty()
        return if (profile.isNotEmpty()) StatedName.Stated(profile) else StatedName.None
    }

    // "my name", "mera naam", "mera poora naam". Not "my father's name": the word before "name" must be the owner.
    private val OWN_NAME = Regex("""\b(?:my|mera|meraa)\s+(?:full\s+|poora\s+|pura\s+)?(?:name|naam)\b""", RegexOption.IGNORE_CASE)

    private fun read(db: SQLiteDatabase): List<NameNote> = db.rawQuery(
        """
        SELECT text, subject, predicate, object FROM memories
        WHERE deleted_at IS NULL AND is_current = 1
          AND ((subject = ? AND predicate = ?) OR text LIKE '%name%' OR text LIKE '%naam%')
        ORDER BY created_at DESC, id DESC LIMIT $NOTE_LIMIT
        """.trimIndent(),
        arrayOf(MemoryRuleExtractor.SUBJECT_USER, MemoryRuleExtractor.PREDICATE_NAME)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(NameNote(cursor.getString(0).orEmpty(), cursor.getString(1), cursor.getString(2), cursor.getString(3)))
            }
        }
    }

    private const val NOTE_LIMIT = 20
}
