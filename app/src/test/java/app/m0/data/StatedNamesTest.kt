package app.m0.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which name answers "what is my name": the one the user told M0, never a name printed in a file. */
class StatedNamesTest {

    private fun typed(text: String, name: String) = NameNote(text, "user", "name", name)

    private fun plain(text: String) = NameNote(text, null, null, null)

    @Test
    fun `a saved name statement is the stated name`() {
        val notes = listOf(typed("My name is Ravi Kumar", "Ravi Kumar"))

        assertEquals(StatedName.Stated("Ravi Kumar"), StatedNames.decide(notes, profileName = null))
    }

    @Test
    fun `the newest statement wins over an older one`() {
        val notes = listOf(typed("My name is Sam", "Sam"), typed("My name is Ravi", "Ravi"))

        assertEquals(StatedName.Stated("Sam"), StatedNames.decide(notes, profileName = "Ravi"))
    }

    @Test
    fun `a stated name beats the name in Settings`() {
        assertEquals(
            StatedName.Stated("Ravi"),
            StatedNames.decide(listOf(typed("My name is Ravi", "Ravi")), profileName = "Sam")
        )
    }

    @Test
    fun `a note edited in the Memory tab is not trusted for its old typed name`() {
        val notes = listOf(typed("Call me by my nickname", "Ravi"))

        assertEquals(StatedName.Unclear, StatedNames.decide(notes, profileName = null))
    }

    @Test
    fun `a typed note with no typed columns is read the same way`() {
        assertEquals(StatedName.Stated("Ravi Kumar"), StatedNames.decide(listOf(plain("My name is Ravi Kumar")), null))
        assertEquals(StatedName.Stated("Ravi"), StatedNames.decide(listOf(plain("mera naam Ravi hai")), null))
    }

    @Test
    fun `a note about the name that cannot be read as one name leaves the question to the model`() {
        assertEquals(StatedName.Unclear, StatedNames.decide(listOf(plain("my name is Ravi and I live in Pune")), null))
        assertEquals(StatedName.Unclear, StatedNames.decide(listOf(plain("my name is not Ravi")), null))
        assertEquals(StatedName.Unclear, StatedNames.decide(listOf(plain("My full name: Ravi Kumar Sharma")), "Sam"))
    }

    @Test
    fun `notes about other names are skipped`() {
        val notes = listOf(
            plain("Father's name is Mohan Lal"),
            plain("my dog's name is Tommy"),
            plain("Name of the college: Test Institute")
        )

        assertEquals(StatedName.None, StatedNames.decide(notes, profileName = null))
        assertEquals(StatedName.Stated("Sam"), StatedNames.decide(notes, profileName = "Sam"))
    }

    @Test
    fun `nothing stated means a name printed in a file may answer`() {
        assertEquals(StatedName.None, StatedNames.decide(emptyList(), profileName = null))
        assertEquals(StatedName.None, StatedNames.decide(emptyList(), profileName = "  "))
        assertEquals(StatedName.Stated("Sam"), StatedNames.decide(emptyList(), profileName = " Sam "))
    }
}
