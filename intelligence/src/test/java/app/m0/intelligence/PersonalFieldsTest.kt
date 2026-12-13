package app.m0.intelligence

import app.m0.intelligence.engine.LabelledValues
import app.m0.intelligence.engine.PersonalKind
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Made-up people only: nothing here is a real name, date or number. */
class PersonalFieldsTest {

    private fun chunk(id: Long, doc: Long, text: String, page: Int = 1) =
        RankedChunk(chunkId = id, documentId = doc, documentName = "file$doc.pdf", page = page, text = text, score = 1.0)

    private fun names(text: String) = LabelledValues.personalValuesIn(text, PersonalKind.NAME)
    private fun fathers(text: String) = LabelledValues.personalValuesIn(text, PersonalKind.FATHER_NAME)
    private fun mothers(text: String) = LabelledValues.personalValuesIn(text, PersonalKind.MOTHER_NAME)
    private fun births(text: String) = LabelledValues.personalValuesIn(text, PersonalKind.DATE_OF_BIRTH)
    private val none = emptyList<String>()

    // ---- the question ------------------------------------------------------------------------

    @Test
    fun `own name questions in English and Hinglish`() {
        listOf(
            "what is my name", "What's my name?", "tell me my full name", "my name please",
            "mera naam kya hai", "mera naam batao", "naam kya hai mera", "meri naam", "what is my name in my aadhaar",
            "aadhaar mein mera naam kya hai", "मेरा नाम क्या है"
        ).forEach { assertEquals(PersonalKind.NAME, LabelledValues.personalKindAsked(it), it) }
    }

    @Test
    fun `parents questions in English and Hinglish`() {
        listOf(
            "papa ka naam", "what is my father's name", "what is my father’s name", "mere papa ka naam kya hai",
            "father name", "name of my father", "pitaji ka naam", "पापा का नाम"
        ).forEach { assertEquals(PersonalKind.FATHER_NAME, LabelledValues.personalKindAsked(it), it) }
        listOf(
            "my mother's name", "maa ka naam", "mummy ka naam kya hai", "name of my mother", "mom's name",
            "मां का नाम"
        ).forEach { assertEquals(PersonalKind.MOTHER_NAME, LabelledValues.personalKindAsked(it), it) }
    }

    @Test
    fun `date of birth questions in English and Hinglish`() {
        listOf(
            "what is my date of birth", "my dob", "what is my d.o.b", "what is my D.O.B.?", "my birth date",
            "meri janam tithi kya hai", "janam tithi", "janam tithi batao", "janm tithi", "meri जन्मतिथि क्या है"
        ).forEach { assertEquals(PersonalKind.DATE_OF_BIRTH, LabelledValues.personalKindAsked(it), it) }
    }

    @Test
    fun `a question about something else with the word name in it is not ours`() {
        listOf(
            "what is the name of my college", "what is my file name", "what is my username", "what is my user name",
            "what is my bank name", "what is the name of the hospital", "what is my husband's name",
            "what is my wife's name", "what is my last name", "what is my pet name", "what is my company name",
            "what is my pan card name", "what is the name of the father", "what is the father's name in the agreement",
            "name of the institute", "naam kya hai", "uska naam kya hai", "mere college ka naam kya hai",
            "mere bhai ka naam", "what is my name and dob"
        ).forEach { assertNull(LabelledValues.personalKindAsked(it), it) }
    }

    @Test
    fun `statements, other people and other questions are not ours`() {
        listOf(
            "my name is Ravi", "my name is", "mera naam hai", "mera naam Ravi hai", "who am I", "dob of Ravi",
            "what is the date of birth", "what is the dob", "how old am I", "my birthday is in march",
            "summarise my result", "what is my roll number", "what is my pnr", "what is in my aadhaar", ""
        ).forEach { assertNull(LabelledValues.personalKindAsked(it), it) }
    }

    @Test
    fun `an identifier question keeps its own family`() {
        assertNull(LabelledValues.personalKindAsked("student id number"))
        assertNull(LabelledValues.passageQuery("what is my roll number"))
        assertFalse(LabelledValues.asksForOwnName("what is my roll number"))
    }

    @Test
    fun `asksForOwnName is true only for the user's own name`() {
        assertTrue(LabelledValues.asksForOwnName("what is my name"))
        assertTrue(LabelledValues.asksForOwnName("mera naam kya hai"))
        assertFalse(LabelledValues.asksForOwnName("papa ka naam"))
        assertFalse(LabelledValues.asksForOwnName("my dob"))
        assertFalse(LabelledValues.asksForOwnName("what is the name of my college"))
    }

    @Test
    fun `the search text for a Hinglish question is the English label, plus the document asked about`() {
        assertEquals("Father's Name Name of Father", LabelledValues.passageQuery("papa ka naam"))
        assertEquals("Date of Birth DOB", LabelledValues.passageQuery("meri janam tithi kya hai"))
        assertEquals("Date of Birth DOB aadhaar", LabelledValues.passageQuery("what is my dob in my aadhaar"))
        assertNull(LabelledValues.passageQuery("summarise my result"))
    }

    // ---- plain "Name" must not be read as another kind of name --------------------------------

    @Test
    fun `plain Name is not Father's Name, Mother's Name or Husband's Name`() {
        assertEquals(none, names("Father's Name: MOHAN RAO"))
        assertEquals(none, names("Fathers Name : MOHAN RAO"))
        assertEquals(none, names("Father’s Name: MOHAN RAO"))
        assertEquals(none, names("Mother's Name: LATA RAO"))
        assertEquals(none, names("Husband's Name: TEST HUSBAND"))
        assertEquals(none, names("Name of Father: MOHAN RAO"))
        assertEquals(none, names("Candidate's Father Name: MOHAN RAO"))
    }

    @Test
    fun `plain Name is not the name of a college, institute, hospital, bank, file or user`() {
        assertEquals(none, names("Name of the College: Test College of Engineering"))
        assertEquals(none, names("Name of Institute : Test Institute"))
        assertEquals(none, names("Name of the Hospital: Test Care Hospital"))
        assertEquals(none, names("Name of School: Test Public School"))
        assertEquals(none, names("Name of the Employer: Test Pvt Ltd"))
        assertEquals(none, names("Hospital Name: Test Care Hospital"))
        assertEquals(none, names("College Name: Test College"))
        assertEquals(none, names("Bank Name: Test Bank"))
        assertEquals(none, names("File Name: report.pdf"))
        assertEquals(none, names("User Name: testuser"))
        assertEquals(none, names("Account Name: Test Savings"))
        assertEquals(none, names("Company Name: Test Traders"))
        assertEquals(none, names("First Name: Test"))
        assertEquals(none, names("Nominee Name: TEST NOMINEE"))
    }

    @Test
    fun `a name label that is not followed by a clean name gives nothing`() {
        assertEquals(none, names("Name Father's Name Mother's Name"), "a header row")
        assertEquals(none, names("Name | Roll No | Marks"), "a table")
        assertEquals(none, names("Name : Class : 10"), "the next field")
        assertEquals(none, names("Name: the student was absent"), "a sentence")
        assertEquals(none, names("The name Ravi Kumar appears here"), "a name inside prose")
        assertEquals(none, names("Name: Test One Two Three Four Five"), "more than five words")
        assertEquals(none, names("Name: N/A"))
        assertEquals(none, names("Name: Mr."))
        assertEquals(none, names("Names: ASHA RAO"), "a longer word")
        assertEquals(none, names("Filename: ASHA RAO"))
        assertEquals(none, names("Name and address of the college"))
    }

    @Test
    fun `labels that do mean the person are read`() {
        assertEquals(listOf("ASHA RAO"), names("Roll No : 1111222233334\nName : ASHA RAO"))
        assertEquals(listOf("Asha Rao"), names("Candidate Name: Asha Rao"))
        assertEquals(listOf("ASHA RAO"), names("Name of the Candidate: ASHA RAO"))
        assertEquals(listOf("Asha Rao Kumar"), names("Full Name - Asha Rao Kumar"))
        assertEquals(listOf("ASHA RAO"), names("Student Name :ASHA RAO\nSection A"))
        assertEquals(listOf("ASHA RAO"), names("Name\nASHA RAO\nFather's Name\nMOHAN RAO"))
        assertEquals(listOf("K. Test Kumar"), names("Name: K. Test Kumar"))
        assertEquals(listOf("Asha Rao"), names("Name: Asha Rao."), "a closing full stop is not part of it")
        assertEquals(listOf("Asha Kumar"), names("Name: Asha Kumar."))
        assertEquals(listOf("Asha K."), names("Name: Asha K."), "an initial keeps its stop")
        assertEquals(listOf("TEST ABDUL BIN SALIM"), names("Name: TEST ABDUL BIN SALIM"))
        assertEquals(listOf("ASHA RAO"), names("Name: ASHA RAO 2020"), "digits start the next column")
    }

    @Test
    fun `fields printed side by side are cut at the next label`() {
        val row = "Name: ASHA RAO Father's Name: MOHAN RAO Mother's Name: LATA RAO DOB: 12/05/2000 Roll No: 5"
        assertEquals(listOf("ASHA RAO"), names(row))
        assertEquals(listOf("MOHAN RAO"), fathers(row))
        assertEquals(listOf("LATA RAO"), mothers(row))
        assertEquals(listOf("12/05/2000"), births(row))
    }

    @Test
    fun `father and mother labels, and nobody else's`() {
        assertEquals(listOf("MOHAN RAO"), fathers("Father's Name : MOHAN RAO"))
        assertEquals(listOf("Mohan Rao"), fathers("Name of Father: Mohan Rao"))
        assertEquals(listOf("Mohan Rao"), fathers("Father Name\nMohan Rao"))
        assertEquals(listOf("Lata Rao"), mothers("Mother Name - Lata Rao"))
        assertEquals(none, fathers("Husband's Father's Name: TEST OTHER"))
        assertEquals(none, fathers("Grandfather's Name: TEST GRAND"))
        assertEquals(none, fathers("Father/Husband Name: TEST SOMEONE"), "could be the husband")
        assertEquals(none, mothers("Father's Name: MOHAN RAO"))
    }

    // ---- date of birth -----------------------------------------------------------------------

    @Test
    fun `date of birth in the formats printed on Indian documents`() {
        assertEquals(listOf("12/05/2000"), births("DOB: 12/05/2000"))
        assertEquals(listOf("12-05-2000"), births("Date of Birth : 12-05-2000"))
        assertEquals(listOf("12.05.2000"), births("D.O.B.: 12.05.2000"))
        assertEquals(listOf("5th March 2000"), births("D.O.B.: 5th March 2000"))
        assertEquals(listOf("05-Mar-2000"), births("Birth Date 05-Mar-2000"))
        assertEquals(listOf("12/05/2000"), births("Date of Birth (DD/MM/YYYY): 12/05/2000"))
        assertEquals(listOf("2000-05-12"), births("DOB 2000-05-12"))
        assertEquals(listOf("05 Mar 2000"), births("Date of Birth\n05 Mar 2000"))
        assertEquals(listOf("March 5, 2000"), births("DOB: March 5, 2000"))
    }

    @Test
    fun `a date of birth that is not a clean date, or is someone else's, is not a value`() {
        assertEquals(none, births("DOB: 12/05/00"), "two-digit year is ambiguous")
        assertEquals(none, births("DOB: 31/13/2000"))
        assertEquals(none, births("DOB: 12/05/1800"))
        assertEquals(none, births("DOB: soon"))
        assertEquals(none, births("DOB: 12/05/20001"))
        assertEquals(none, births("Dobby 12/05/2000"))
        assertEquals(none, births("Spouse DOB: 12/05/1990"))
        assertEquals(none, births("Father's Date of Birth: 12/05/1960"))
        assertEquals(none, births("Date of Birth"), "label at the end of the page")
    }

    // ---- the answer --------------------------------------------------------------------------

    private val result = chunk(1, 4, "University One View Student Result\nRoll No : 1111222233334\nName : ASHA RAO\nFather's Name : MOHAN RAO")

    @Test
    fun `the name is copied with its file and page, and Father's Name is not offered for a name question`() {
        val found = LabelledValues.find("what is my name", listOf(result))

        found as AnswerOutcome.Found
        assertEquals("ASHA RAO", found.value)
        assertEquals("NAME", found.label)
        assertEquals(4L, found.documentId)
        assertTrue(found.confidence < 0.9, "a copied value is not confirmed")
    }

    @Test
    fun `Hinglish questions find the same labels`() {
        val father = LabelledValues.find("papa ka naam", listOf(result))
        father as AnswerOutcome.Found
        assertEquals("MOHAN RAO", father.value)
        assertEquals("FATHER'S NAME", father.label)

        val born = LabelledValues.find("meri janam tithi kya hai", listOf(chunk(2, 5, "Aadhaar\nDOB: 12/05/2000\nMale")))
        born as AnswerOutcome.Found
        assertEquals("12/05/2000", born.value)
        assertEquals("DATE OF BIRTH", born.label)
    }

    @Test
    fun `a name the user told M0 wins over the file, the father's name does not depend on it`() {
        assertNull(LabelledValues.find("what is my name", listOf(result), ownNameStated = true))
        assertNull(LabelledValues.find("mera naam kya hai", listOf(result), ownNameStated = true))
        val father = LabelledValues.find("papa ka naam", listOf(result), ownNameStated = true)
        assertTrue(father is AnswerOutcome.Found)
    }

    @Test
    fun `two different names are both shown, one name in two cases is one answer`() {
        val upper = chunk(3, 6, "Name: ASHA RAO")
        val mixed = chunk(4, 7, "Candidate Name: Asha Rao", page = 2)
        val other = chunk(5, 8, "Name: SOMEONE ELSE")

        assertTrue(LabelledValues.find("what is my name", listOf(upper, mixed)) is AnswerOutcome.Found)
        val ambiguous = LabelledValues.find("what is my name", listOf(upper, other))
        ambiguous as AnswerOutcome.Ambiguous
        assertEquals(listOf("ASHA RAO", "SOMEONE ELSE"), ambiguous.candidates.map { it.value })
    }

    @Test
    fun `the same date written two ways is one answer`() {
        val a = chunk(3, 6, "DOB: 12/05/2000")
        val b = chunk(4, 7, "Date of Birth: 12-05-2000")
        assertTrue(LabelledValues.find("my dob", listOf(a, b)) is AnswerOutcome.Found)
    }

    @Test
    fun `no printed label means no answer, left to the normal path`() {
        assertNull(LabelledValues.find("what is my name", listOf(chunk(9, 9, "Lab report. Age : 20 Yrs."))))
        assertNull(LabelledValues.find("what is my name", listOf(chunk(9, 9, "Father's Name: MOHAN RAO"))))
        assertNull(LabelledValues.find("what is the name of my college", listOf(result)))
    }
}
