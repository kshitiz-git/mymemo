package app.m0.core.data.memory

import app.m0.core.domain.model.MemoryType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MemorySupersessionTest {

    private fun name(value: String, confidence: Double = 0.6, origin: String = MemoryOrigin.RULE) = MemoryWrite(
        type = MemoryType.Identity,
        subject = "user",
        predicate = "name",
        objectText = value,
        confidence = confidence,
        origin = origin
    )

    private fun existing(
        id: Long,
        text: String,
        predicate: String?,
        objectText: String?,
        confidence: Double = 0.6,
        subject: String? = "user"
    ) = ExistingMemory(id, text, subject, predicate, objectText, confidence)

    @Test
    fun `a plain note with no subject or predicate is always inserted and never replaces anything`() {
        val rows = listOf(existing(1, "my wifi pass is 1", "name", "x"))
        assertEquals(SupersessionPlan.Insert(emptyList()), MemorySupersession.plan(MemoryWrite.NOTE, rows))
        val subjectOnly = MemoryWrite(subject = "user", objectText = "x")
        assertEquals(SupersessionPlan.Insert(emptyList()), MemorySupersession.plan(subjectOnly, rows))
    }

    @Test
    fun `a new name replaces the current name`() {
        val rows = listOf(existing(7, "my name is Raj", "name", "Raj"))
        assertEquals(SupersessionPlan.Insert(listOf(7L)), MemorySupersession.plan(name("Sam"), rows))
    }

    @Test
    fun `the same name in any letter case writes nothing`() {
        val rows = listOf(existing(7, "my name is Raj", "name", "Raj"))
        assertEquals(SupersessionPlan.Skip(7L), MemorySupersession.plan(name("raj"), rows))
        assertEquals(SupersessionPlan.Skip(7L), MemorySupersession.plan(name("RAJ  "), rows))
    }

    @Test
    fun `a rule never downgrades a command, and a command replaces the rule that said the same thing`() {
        val command = existing(1, "my name is Raj", "name", "Raj", confidence = 1.0)
        assertEquals(SupersessionPlan.Skip(1L), MemorySupersession.plan(name("Raj", 0.6), listOf(command)))

        val rule = existing(2, "my name is Raj", "name", "Raj", confidence = 0.6)
        val promote = MemorySupersession.plan(name("Raj", 1.0, MemoryOrigin.USER_COMMAND), listOf(rule))
        assertEquals(SupersessionPlan.Insert(listOf(2L)), promote)
    }

    @Test
    fun `an edited row no longer counts as holding the fact it used to`() {
        // The user rewrote "my name is Raj" to something else in the Memory tab; `object` is still "Raj".
        val edited = existing(3, "call me R", "name", "Raj")
        assertEquals(SupersessionPlan.Insert(listOf(3L)), MemorySupersession.plan(name("Raj"), listOf(edited)))
    }

    @Test
    fun `a different subject or predicate is left alone`() {
        val rows = listOf(
            existing(1, "my name is Raj", "name", "Raj", subject = "someone-else"),
            existing(2, "I work on M0", "works_on", "M0")
        )
        assertEquals(SupersessionPlan.Insert(emptyList()), MemorySupersession.plan(name("Sam"), rows))
    }

    @Test
    fun `projects and preferences hold many values at once`() {
        val project = MemoryWrite(MemoryType.Project, "user", "works_on", "Foo", 0.6, MemoryOrigin.RULE)
        val rows = listOf(existing(1, "I work on M0", "works_on", "M0"))
        assertEquals(SupersessionPlan.Insert(emptyList()), MemorySupersession.plan(project, rows))

        val prefers = MemoryWrite(MemoryType.Preference, "user", "prefers", "coffee", 0.6, MemoryOrigin.RULE)
        val tea = listOf(existing(2, "I prefer tea", "prefers", "tea"))
        assertEquals(SupersessionPlan.Insert(emptyList()), MemorySupersession.plan(prefers, tea))
    }

    @Test
    fun `the same project or preference twice writes nothing`() {
        val project = MemoryWrite(MemoryType.Project, "user", "works_on", "m0", 0.6, MemoryOrigin.RULE)
        val rows = listOf(existing(1, "I work on M0", "works_on", "M0"))
        assertEquals(SupersessionPlan.Skip(1L), MemorySupersession.plan(project, rows))
    }

    @Test
    fun `an unlisted predicate replaces by subject and predicate alone`() {
        val city = MemoryWrite(MemoryType.Identity, "user", "lives_in", "Pune", 1.0, MemoryOrigin.USER_COMMAND)
        val rows = listOf(existing(4, "I live in Delhi", "lives_in", "Delhi", confidence = 1.0))
        assertEquals(SupersessionPlan.Insert(listOf(4L)), MemorySupersession.plan(city, rows))
    }

    @Test
    fun `several current rows in one slot are all replaced`() {
        val rows = listOf(
            existing(1, "my name is A", "name", "A"),
            existing(2, "my name is B", "name", "B")
        )
        assertEquals(SupersessionPlan.Insert(listOf(1L, 2L)), MemorySupersession.plan(name("C"), rows))
    }
}
