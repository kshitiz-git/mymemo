package app.m0.intelligence

import app.m0.intelligence.engine.GradeKind
import app.m0.intelligence.engine.GradePoints
import app.m0.intelligence.engine.GradeValue
import app.m0.intelligence.engine.LabelledValues
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.model.RankedChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * "What was my SGPA in semester 1?" was answered by the language model from a result that prints one
 * block per semester, and it picked another semester's row (owner's phone, 2026-11-27). The value is
 * now copied from the block of the semester the question names. All text below is made up, in the
 * shape of a university "One View" result.
 */
class SemesterGradesTest {

    private fun chunk(id: Long, text: String, doc: Long = 1, name: String = "AKTU_One_View.pdf", page: Int = 1) =
        RankedChunk(chunkId = id, documentId = doc, documentName = name, page = page, text = text, score = 1.0)

    private val header = "University One View Student Result\nRoll No : 1111222233334  Name : TEST STUDENT"
    private val sem1 = "Semester : 1  Even/Odd : ODD  Total Marks Obt. : 712  Result Status : PASS  SGPA : 8.50\n" +
        "BCS101  Engineering Physics  62  A\nBCS102  Engineering Mathematics I  70  A+"
    private val sem2 = "Semester : 2  Even/Odd : EVEN  Total Marks Obt. : 668  Result Status : PASS  SGPA : 7.92\n" +
        "BCS201  Engineering Chemistry  58  B+\nBCS202  Programming for Problem Solving  64  A"
    private val sem3 = "Semester : 3  Even/Odd : ODD  Total Marks Obt. : 690  Result Status : PASS  SGPA : 8.14\n" +
        "BCS301  Data Structures  66  A"

    /** The whole result in one passage, with the overall CGPA on a line of its own at the end. */
    private val whole = chunk(1, "$header\n$sem1\n$sem2\n$sem3\nCGPA : 8.19")

    /** The same result cut into one passage per semester block, as a chunker may leave it. */
    private val blocks = listOf(chunk(10, "$header\n$sem1"), chunk(11, sem2), chunk(12, sem3))

    private val degree = chunk(20, "DEGREE CERTIFICATE\nCGPA: 8.62 out of 10", doc = 2, name = "Degree_Certificate_BE.pdf")

    private fun valueOf(question: String, passages: List<RankedChunk>): String {
        val found = LabelledValues.find(question, passages)
        assertTrue(found is AnswerOutcome.Found, "$question -> $found")
        return (found as AnswerOutcome.Found).value
    }

    private fun valuesOf(question: String, passages: List<RankedChunk>): List<String> {
        val found = LabelledValues.find(question, passages)
        assertTrue(found is AnswerOutcome.Ambiguous, "$question -> $found")
        return (found as AnswerOutcome.Ambiguous).candidates.map { it.value }
    }

    // ---- the semester named is the semester answered ----

    @Test
    fun `the SGPA of the semester named is copied from that semester's own line`() {
        val expected = mapOf(1 to "8.50", 2 to "7.92", 3 to "8.14")
        for ((semester, value) in expected) {
            val found = LabelledValues.find("What was my SGPA in semester $semester?", listOf(whole))
            found as AnswerOutcome.Found
            assertEquals(value, found.value)
            assertEquals("SEMESTER $semester SGPA", found.label)
            assertEquals("AKTU_One_View.pdf", found.documentName)
            assertEquals(1, found.page)
            assertTrue(found.confidence < 0.9, "a copied value is not checksum-confirmed")
        }
    }

    @Test
    fun `every way of naming a semester finds the same block`() {
        val asked = mapOf(
            "What was my SGPA in semester 1?" to "8.50",
            "sem 2 ka sgpa kya hai" to "7.92",
            "SGPA of 1st semester" to "8.50",
            "what is my sgpa in the second sem" to "7.92",
            "semester I SGPA" to "8.50",
            "sem III ka sgpa batao" to "8.14",
            "Sem1 SGPA" to "8.50",
            "pehle semester ka sgpa" to "8.50",
            "2 sem ka sgpa" to "7.92",
            "SGPA for semester-2" to "7.92",
            "Third semester SGPA?" to "8.14",
            "सेमेस्टर 3 का SGPA" to "8.14"
        )
        for ((question, value) in asked) assertEquals(value, valueOf(question, listOf(whole)), question)
    }

    @Test
    fun `a semester block in a passage of its own is read on its own`() {
        val found = LabelledValues.find("sem 2 ka sgpa kya hai", blocks)

        found as AnswerOutcome.Found
        assertEquals("7.92", found.value)
        assertEquals(1L, found.documentId)
        assertEquals("7.92", valueOf("What was my SGPA in semester 2?", blocks.reversed()))
        assertEquals("8.50", valueOf("What was my SGPA in semester 1?", blocks.reversed()))
    }

    // ---- no semester named ----

    @Test
    fun `with no semester named every printed semester is a candidate, best passage first`() {
        assertEquals(
            listOf("8.50 (Semester 1)", "7.92 (Semester 2)", "8.14 (Semester 3)"),
            valuesOf("What is my SGPA?", listOf(whole))
        )
        assertEquals(
            listOf("8.14 (Semester 3)", "8.50 (Semester 1)"),
            valuesOf("What is my SGPA?", listOf(blocks[2], blocks[0]))
        )
        val ambiguous = LabelledValues.find("What is my SGPA?", blocks) as AnswerOutcome.Ambiguous
        assertEquals(listOf("SGPA"), ambiguous.candidates.map { it.label }.distinct())
    }

    @Test
    fun `one value printed twice is one answer, two semesters with the same SGPA are two`() {
        // An overlapping passage repeats the SGPA line without the "Semester" part of it.
        val overlap = chunk(40, "Result Status : PASS  SGPA : 8.50\nBCS101  Engineering Physics  62  A")
        assertEquals(
            listOf("8.50 (Semester 1)", "7.92 (Semester 2)", "8.14 (Semester 3)"),
            valuesOf("What is my SGPA?", listOf(whole, overlap))
        )

        val same = chunk(41, "$sem1\nSemester : 4  Even/Odd : EVEN  Total Marks Obt. : 701  Result Status : PASS  SGPA : 8.50")
        assertEquals(listOf("8.50 (Semester 1)", "8.50 (Semester 4)"), valuesOf("What is my SGPA?", listOf(same)))
    }

    @Test
    fun `a single printed value with no semester in front of it is copied as it is`() {
        val found = LabelledValues.find("What is my SGPA?", listOf(chunk(42, "Result Status : PASS  SGPA : 9.10")))
        found as AnswerOutcome.Found
        assertEquals("9.10", found.value)
        assertEquals("SGPA", found.label)
    }

    // ---- a semester that is not printed ----

    @Test
    fun `a semester the file does not print is never answered with another semester's value`() {
        assertTrue(LabelledValues.find("What was my SGPA in semester 7?", listOf(whole)) is AnswerOutcome.NotFound)
        assertTrue(LabelledValues.find("sem 5 ka sgpa", blocks) is AnswerOutcome.NotFound)
        assertTrue(LabelledValues.find("What was my SGPA in 8th semester?", listOf(whole)) is AnswerOutcome.NotFound)
    }

    @Test
    fun `a value with no semester in front of it might be the one asked, so it is not called missing`() {
        // The passage starts below its "Semester : 4" line.
        val cut = chunk(43, "Result Status : PASS  SGPA : 9.10\nBCS401  Operating Systems  60  A")
        assertNull(LabelledValues.find("What was my SGPA in semester 4?", listOf(whole, cut)))
        assertNull(LabelledValues.find("What was my SGPA in semester 4?", listOf(cut)))
        assertNull(LabelledValues.find("What was my SGPA in semester 4?", listOf(degree)), "no SGPA printed at all")
    }

    @Test
    fun `a combined semesters line does not take the semester printed before it`() {
        val text = "Semester : 1  Even/Odd : ODD  Result Status : PASS  SGPA : 8.50\n" +
            "Session : 2025-26  Semesters : 3,4  Result : PASS  SGPA : 9.00"
        val page = chunk(44, text)

        assertEquals("8.50", valueOf("What was my SGPA in semester 1?", listOf(page)))
        assertEquals(listOf("8.50 (Semester 1)", "9.00"), valuesOf("What is my SGPA?", listOf(page)))
        assertNull(LabelledValues.find("What was my SGPA in semester 3?", listOf(page)))
    }

    // ---- two files ----

    @Test
    fun `two files printing different values for the semester are both shown with their file`() {
        val other = chunk(50, "Semester : 1  Even/Odd : ODD  Result Status : PASS  SGPA : 8.40", doc = 9, name = "Other_Result.pdf")
        val ambiguous = LabelledValues.find("What was my SGPA in semester 1?", listOf(whole, other))

        ambiguous as AnswerOutcome.Ambiguous
        assertEquals(listOf("8.50", "8.40"), ambiguous.candidates.map { it.value })
        assertEquals(listOf("AKTU_One_View.pdf", "Other_Result.pdf"), ambiguous.candidates.map { it.documentName })
        assertEquals("SEMESTER 1 SGPA", ambiguous.candidates.first().label)

        val again = chunk(51, "Semester : 1  Even/Odd : ODD  Result Status : PASS  SGPA : 8.50", page = 2)
        assertEquals("8.50", valueOf("What was my SGPA in semester 1?", listOf(whole, again)))
    }

    // ---- how the page spells it ----

    @Test
    fun `the semester and the value are read as printed on real pages and photos`() {
        fun sgpa(text: String) = GradePoints.valuesIn(text, GradeKind.SGPA)

        assertEquals(listOf(GradeValue(1, "8.50")), sgpa(sem1))
        assertEquals(listOf(GradeValue(1, "8.50")), sgpa("Sem 1  SGPA : 8.50"))
        assertEquals(listOf(GradeValue(2, "7.92")), sgpa("Semester 2  Even/Odd EVEN  SGPA  7.92"))
        assertEquals(listOf(GradeValue(1, "8.50")), sgpa("1st Semester\nSubjects ...\nSGPA : 8.50"))
        assertEquals(listOf(GradeValue(1, "8.50")), sgpa("Semester : I  Even/Odd : ODD  SGPA : 8.50"))
        assertEquals(listOf(GradeValue(4, "8.5")), sgpa("SEMESTER-IV RESULT   sgpa = 8.5"))
        assertEquals(listOf(GradeValue(null, "8.50")), sgpa("SGPA : 8.50"))
    }

    @Test
    fun `a number that may be cut or is not a grade point is not copied`() {
        fun sgpa(text: String) = GradePoints.valuesIn(text, GradeKind.SGPA).map { it.value }

        assertEquals(emptyList<String>(), sgpa("Semester : 1  Result Status : PASS  SGPA : 8."), "a passage ending inside 8.50")
        assertEquals(emptyList<String>(), sgpa("Semester : 1  SGPA : 8.5000"))
        assertEquals(emptyList<String>(), sgpa("Semester : 1  Total Marks Obt. : 712  SGPA : 712"))
        assertEquals(emptyList<String>(), sgpa("Semester : 1  SGPA : 11.5"))
        assertEquals(listOf("10.00"), sgpa("Semester : 1  SGPA : 10.00"))
        assertEquals(emptyList<String>(), sgpa("SGPA  CGPA\n8.50  8.62"), "a header row has no value next to its label")
    }

    // ---- CGPA ----

    @Test
    fun `the CGPA on a degree certificate is copied, and is never an SGPA`() {
        val found = LabelledValues.find("What CGPA is on my degree certificate?", listOf(degree))
        found as AnswerOutcome.Found
        assertEquals("8.62", found.value)
        assertEquals("CGPA", found.label)
        assertEquals("Degree_Certificate_BE.pdf", found.documentName)

        assertNull(LabelledValues.find("What is my SGPA?", listOf(degree)), "a CGPA is not an SGPA")
        assertEquals("8.19", valueOf("What is my CGPA?", listOf(whole)), "the overall CGPA, not a semester's SGPA")
        assertEquals("8.50", valueOf("What was my SGPA in semester 1?", listOf(whole, degree)))
    }

    @Test
    fun `a CGPA on a line of its own does not belong to the semester above it, one on the semester line does`() {
        assertEquals(listOf(GradeValue(null, "8.19")), GradePoints.valuesIn(whole.text, GradeKind.CGPA))
        val together = "Semester : 3  Even/Odd : ODD  SGPA : 8.14  CGPA : 8.19"
        assertEquals(listOf(GradeValue(3, "8.19")), GradePoints.valuesIn(together, GradeKind.CGPA))
        assertEquals(listOf(GradeValue(3, "8.14")), GradePoints.valuesIn(together, GradeKind.SGPA))
        assertNull(LabelledValues.find("What was my CGPA in semester 2?", listOf(whole)))
    }

    @Test
    fun `a CGPA in two files lists both with their file`() {
        val ambiguous = LabelledValues.find("What CGPA is on my degree certificate?", listOf(degree, whole))

        ambiguous as AnswerOutcome.Ambiguous
        assertEquals(listOf("8.62", "8.19"), ambiguous.candidates.map { it.value })
        assertEquals("Degree_Certificate_BE.pdf", ambiguous.candidates.first().documentName)
    }

    // ---- what is left alone ----

    @Test
    fun `a question about what SGPA is, or how to calculate it, is left to the normal answer`() {
        for (question in listOf(
            "How is SGPA calculated?", "What does SGPA mean?", "SGPA full form", "convert my CGPA to percentage",
            "sgpa kaise nikalte hain", "What is the formula for SGPA?"
        )) assertNull(LabelledValues.find(question, listOf(whole, degree)), question)
    }

    @Test
    fun `questions about the result that name no SGPA or CGPA are not taken`() {
        assertNull(LabelledValues.find("What was my result in semester 1?", listOf(whole)))
        assertNull(LabelledValues.find("summarise my result", listOf(whole)))
        assertNull(LabelledValues.find("What was my total marks in semester 2?", listOf(whole)))
        assertNull(LabelledValues.find("What is my SGPA and CGPA?", listOf(whole)), "two kinds in one question")
    }

    @Test
    fun `identifier questions on the same result still copy their identifier`() {
        val roll = LabelledValues.find("What is my roll number in semester 1 result?", listOf(whole))
        roll as AnswerOutcome.Found
        assertEquals("1111222233334", roll.value)
        assertEquals("ROLL NO", roll.label)
    }

    @Test
    fun `the wider second look searches with the label and the semester`() {
        assertEquals("SGPA Semester 1", LabelledValues.passageQuery("What was my SGPA in semester 1?"))
        assertEquals("SGPA Semester 1 Semester 2", LabelledValues.passageQuery("sem 1 aur sem 2 ka sgpa"))
        assertEquals("CGPA", LabelledValues.passageQuery("What is my CGPA?"))
        assertNull(LabelledValues.passageQuery("summarise my result"))
        assertNull(LabelledValues.passageQuery("How is SGPA calculated?"))
    }
}
