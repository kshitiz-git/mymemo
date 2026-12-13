package app.m0.core.data.memory

/** One current memory row, as far as supersession needs to see it. */
data class ExistingMemory(
    val id: Long,
    val text: String,
    val subject: String?,
    val predicate: String?,
    val objectText: String?,
    val confidence: Double
)

/** What to do with a new typed memory, decided before any SQL runs. */
sealed interface SupersessionPlan {
    /** The same fact is already current. Write nothing and answer with [existingId]. */
    data class Skip(val existingId: Long) : SupersessionPlan

    /** Write the new row, then mark every id in [supersedeIds] `is_current = 0, superseded_by = new`. */
    data class Insert(val supersedeIds: List<Long>) : SupersessionPlan
}

/**
 * The rules of PERSONAL_MEMORY_ARCHITECTURE.md §3 and §8 (failure 2), as a pure function so they are
 * tested without a database. The repository loads the current rows that share the new row's subject,
 * calls [plan], and carries out the answer inside the write transaction.
 *
 * 1. Same subject, same predicate and same object text (case-insensitive): the fact is already known.
 *    Nothing is written, unless the new row is more certain than the old one (a command over a rule),
 *    in which case the old row is replaced so the user's own words win.
 * 2. Same non-null subject and predicate with a different object: the new row replaces the old one,
 *    except for the predicates in [MULTI_VALUED_PREDICATES], where several values are true at once.
 *
 * A row with no subject or no predicate is a plain note and is never deduplicated or replaced.
 */
object MemorySupersession {

    /**
     * Predicates that hold many values at once: a person works on several projects and prefers several
     * things. Replacing on these would hide a true memory the user never contradicted. `name` is the
     * single-valued case; it, and any predicate not listed here, replaces.
     */
    val MULTI_VALUED_PREDICATES: Set<String> = setOf(
        MemoryRuleExtractor.PREDICATE_WORKS_ON,
        MemoryRuleExtractor.PREDICATE_PREFERS,
        MemoryRuleExtractor.PREDICATE_DISLIKES,
        MemoryRuleExtractor.PREDICATE_AVOIDS
    )

    fun plan(incoming: MemoryWrite, currentWithSameSubject: List<ExistingMemory>): SupersessionPlan {
        val subject = incoming.subject?.trim()?.takeIf(String::isNotEmpty) ?: return SupersessionPlan.Insert(emptyList())
        val predicate = incoming.predicate?.trim()?.takeIf(String::isNotEmpty) ?: return SupersessionPlan.Insert(emptyList())
        val newObject = incoming.objectText?.trim()?.takeIf(String::isNotEmpty)

        val sameSlot = currentWithSameSubject.filter {
            it.subject.equalsText(subject) && it.predicate.equalsText(predicate)
        }
        val supersede = LinkedHashSet<Long>()

        if (newObject != null) {
            // An edit in the Memory tab changes `text` but not `object`, so a row only counts as
            // already holding the fact while its text still says it.
            val sameFact = sameSlot.filter {
                it.objectText.equalsText(newObject) && it.text.contains(newObject, ignoreCase = true)
            }
            if (sameFact.isNotEmpty()) {
                val surest = sameFact.maxByOrNull { it.confidence }!!
                if (surest.confidence >= incoming.confidence) return SupersessionPlan.Skip(surest.id)
                sameFact.forEach { supersede += it.id }
            }
        }

        if (predicate !in MULTI_VALUED_PREDICATES) {
            sameSlot.forEach { supersede += it.id }
        }
        return SupersessionPlan.Insert(supersede.toList())
    }

    private fun String?.equalsText(other: String): Boolean = this != null && this.trim().equals(other, ignoreCase = true)
}
