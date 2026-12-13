package app.m0.intelligence

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.intelligence.router.FileIntent
import app.m0.intelligence.router.FilePeriod
import app.m0.intelligence.router.FileQuestion
import app.m0.intelligence.router.FileQuestionQueries
import app.m0.intelligence.router.FileQuestionRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class FileQuestionRouterTest {

    private fun route(question: String) = FileQuestionRouter.route(question)

    private fun assertRoutes(expected: FileQuestion, question: String) =
        assertEquals(expected, route(question), question)

    private fun assertNotAFileQuestion(question: String) = assertNull(route(question), question)

    @Test
    fun `counting questions in English and Hinglish`() {
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.PDF), "how many PDFs do I have")
        assertRoutes(FileQuestion(FileIntent.COUNT), "How many files do I have?")
        assertRoutes(FileQuestion(FileIntent.COUNT), "how many documents are there in the app")
        assertRoutes(FileQuestion(FileIntent.COUNT), "number of files")
        assertRoutes(FileQuestion(FileIntent.COUNT), "kitni files hai")
        assertRoutes(FileQuestion(FileIntent.COUNT), "Kitni FILES hain?")
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.PDF), "mere paas kitni pdf hai")
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.Image), "kitni photos hain mere phone mein")
        assertRoutes(FileQuestion(FileIntent.COUNT), "kitni files hai batao")
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.Text), "how many text files do I have")
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.Office), "how many excel files do I have")
        assertRoutes(FileQuestion(FileIntent.COUNT, FileType.PDF), "do I have any pdfs")
        assertRoutes(FileQuestion(FileIntent.COUNT, category = Category.Bills), "how many bills do I have")
    }

    @Test
    fun `listing questions in English and Hinglish`() {
        assertRoutes(FileQuestion(FileIntent.LIST), "list my documents")
        assertRoutes(FileQuestion(FileIntent.LIST), "list all the files")
        assertRoutes(FileQuestion(FileIntent.LIST), "what documents do I have")
        assertRoutes(FileQuestion(FileIntent.LIST, FileType.PDF), "show me my pdfs")
        assertRoutes(FileQuestion(FileIntent.LIST, FileType.Image), "show my photos")
        assertRoutes(FileQuestion(FileIntent.LIST, FileType.Office), "show my word documents")
        assertRoutes(FileQuestion(FileIntent.LIST), "kaunsi files hai")
        assertRoutes(FileQuestion(FileIntent.LIST), "kaunsi file hai mere paas")
        assertRoutes(FileQuestion(FileIntent.LIST), "meri files dikhao")
        assertRoutes(FileQuestion(FileIntent.LIST), "recent documents")
        assertRoutes(FileQuestion(FileIntent.LIST), "my latest files")
    }

    @Test
    fun `latest file questions name one file`() {
        assertRoutes(FileQuestion(FileIntent.LATEST, category = Category.Bills), "latest bill")
        assertRoutes(FileQuestion(FileIntent.LATEST, category = Category.Bills), "my most recent bill")
        assertRoutes(FileQuestion(FileIntent.LATEST, category = Category.Bills), "show me my latest bill")
        assertRoutes(FileQuestion(FileIntent.LATEST), "most recent file")
        assertRoutes(FileQuestion(FileIntent.LATEST), "what is the latest file I added")
        assertRoutes(FileQuestion(FileIntent.LATEST, FileType.PDF), "my latest pdf")
        assertRoutes(FileQuestion(FileIntent.LATEST), "the last document I uploaded")
        assertRoutes(FileQuestion(FileIntent.LATEST), "sabse nayi file kaun si hai")
        assertRoutes(FileQuestion(FileIntent.LATEST, category = Category.Insurance), "latest insurance")
    }

    @Test
    fun `an added-in period is a calendar window`() {
        assertRoutes(FileQuestion(FileIntent.LIST, period = FilePeriod.THIS_WEEK), "files added this week")
        assertRoutes(FileQuestion(FileIntent.COUNT, period = FilePeriod.THIS_MONTH), "how many files did I add this month")
        assertRoutes(FileQuestion(FileIntent.COUNT, period = FilePeriod.TODAY), "kitni files aaj aayi")
        assertRoutes(FileQuestion(FileIntent.COUNT, period = FilePeriod.THIS_WEEK), "is hafte kitni files add ki")
        assertRoutes(FileQuestion(FileIntent.LIST, FileType.PDF, period = FilePeriod.TODAY), "pdfs added today")
        assertRoutes(FileQuestion(FileIntent.LATEST, period = FilePeriod.THIS_WEEK), "latest file this week")
    }

    @Test
    fun `Devanagari questions`() {
        assertRoutes(FileQuestion(FileIntent.COUNT), "कितनी फाइलें हैं")
        assertRoutes(FileQuestion(FileIntent.COUNT), "मेरे पास कितनी फ़ाइलें हैं")
        assertRoutes(FileQuestion(FileIntent.LIST), "मेरी फाइलें दिखाओ")
        assertRoutes(FileQuestion(FileIntent.LATEST), "सबसे नई फाइल")
        assertRoutes(FileQuestion(FileIntent.COUNT, period = FilePeriod.TODAY), "आज कितनी फाइलें")
    }

    @Test
    fun `a question about what is inside a file is not a file question`() {
        assertNotAFileQuestion("what is my name")
        assertNotAFileQuestion("how many pages does my resume pdf have")
        assertNotAFileQuestion("what is the latest file format")
        assertNotAFileQuestion("show me the bill amount")
        assertNotAFileQuestion("how many files do I need for a passport")
        assertNotAFileQuestion("what documents do I need for a passport")
        assertNotAFileQuestion("list the documents needed for passport")
        assertNotAFileQuestion("which file has my pan number")
        assertNotAFileQuestion("what is my pan card number")
        assertNotAFileQuestion("how many bills do I have to pay")
        assertNotAFileQuestion("what documents do I have for my car insurance")
        assertNotAFileQuestion("how many files contain the word invoice")
        assertNotAFileQuestion("what is the total of my latest bill")
        assertNotAFileQuestion("kitni file bachi hai")
        assertNotAFileQuestion("mera aadhaar kaunsi file mein hai")
    }

    @Test
    fun `a category alone answers only how many and the latest one`() {
        // "what is my latest bill" asks for the amount, "show my bills" and "what insurance do I have" for contents.
        assertNotAFileQuestion("what is my latest bill")
        assertNotAFileQuestion("show my bills")
        assertNotAFileQuestion("what are my bills")
        assertNotAFileQuestion("what insurance do I have")
        assertNotAFileQuestion("recent bills")
    }

    @Test
    fun `commands, modals and negations are left alone`() {
        assertNotAFileQuestion("open my latest pdf")
        assertNotAFileQuestion("delete all my files")
        assertNotAFileQuestion("how many files can I add")
        assertNotAFileQuestion("how many files are not pdf")
        assertNotAFileQuestion("where is my aadhaar file")
        assertNotAFileQuestion("how many files do you have")
        assertNotAFileQuestion("send my latest file to ravi")
    }

    @Test
    fun `a question with no intent, no noun, or mixed types is not routed`() {
        assertNotAFileQuestion("documents")
        assertNotAFileQuestion("my files")
        assertNotAFileQuestion("I have files")
        assertNotAFileQuestion("today")
        assertNotAFileQuestion("how many")
        assertNotAFileQuestion("most files")
        assertNotAFileQuestion("how many pdfs and images do I have")
        assertNotAFileQuestion("show me the file")
        assertNotAFileQuestion("which file")
        assertNotAFileQuestion("show my text")
        assertNotAFileQuestion("how many word")
        assertNotAFileQuestion("files added today this week")
        assertNotAFileQuestion("how many latest files")
        assertNotAFileQuestion("")
        assertNotAFileQuestion("   ")
    }

    @Test
    fun `a long question is never a file question`() {
        assertNotAFileQuestion("how many files do I have in my phone right now that were added this week please tell me")
    }

    @Test
    fun `period start follows the zone and the week starts on Monday`() {
        val zone = ZoneId.of("Asia/Kolkata")
        // Wednesday 11 Nov 2026, 02:53 in Kolkata.
        val wednesday = ZonedDateTime.of(2026, 11, 11, 2, 53, 0, 0, zone).toInstant().toEpochMilli()
        fun start(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 0, 0, 0, 0, zone).toInstant().toEpochMilli()

        assertEquals(start(2026, 11, 11), FileQuestionQueries.periodStart(FilePeriod.TODAY, wednesday, zone))
        assertEquals(start(2026, 11, 9), FileQuestionQueries.periodStart(FilePeriod.THIS_WEEK, wednesday, zone))
        assertEquals(start(2026, 11, 1), FileQuestionQueries.periodStart(FilePeriod.THIS_MONTH, wednesday, zone))

        val monday = ZonedDateTime.of(2026, 11, 9, 23, 59, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(start(2026, 11, 9), FileQuestionQueries.periodStart(FilePeriod.THIS_WEEK, monday, zone))
        val sunday = ZonedDateTime.of(2026, 11, 15, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(start(2026, 11, 9), FileQuestionQueries.periodStart(FilePeriod.THIS_WEEK, sunday, zone))

        // 23:30 UTC on 11 Nov is already 12 Nov in Kolkata.
        val lateUtc = ZonedDateTime.of(2026, 11, 11, 23, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(start(2026, 11, 12), FileQuestionQueries.periodStart(FilePeriod.TODAY, lateUtc, zone))
    }

    @Test
    fun `the SQL keeps live imported files only and binds its arguments in order`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 11, 11, 2, 53, 0, 0, zone).toInstant().toEpochMilli()

        val plain = FileQuestionQueries.count(FileQuestion(FileIntent.COUNT), now, zone)
        assertTrue(plain.sql.contains("d.deleted_at IS NULL"))
        assertTrue(plain.sql.contains("d.source_kind = 'file'"))
        assertTrue(plain.args.isEmpty())

        val pdf = FileQuestionQueries.count(FileQuestion(FileIntent.COUNT, FileType.PDF), now, zone)
        assertTrue(pdf.sql.contains("d.mime_type LIKE 'application/pdf%'"))
        // The breakdown asks one type at a time, whatever the question named.
        val image = FileQuestionQueries.count(FileQuestion(FileIntent.COUNT), now, zone, FileType.Image)
        assertTrue(image.sql.contains("d.mime_type LIKE 'image/%'"))

        val full = FileQuestionQueries.rows(
            FileQuestion(FileIntent.LIST, FileType.PDF, Category.Bills, FilePeriod.THIS_WEEK), now, zone, 10
        )
        assertEquals(
            listOf("Bills", FileQuestionQueries.periodStart(FilePeriod.THIS_WEEK, now, zone).toString(), "10"),
            full.args
        )
        assertEquals(full.args.size, full.sql.count { it == '?' })
        assertTrue(full.sql.contains("ORDER BY d.added_at DESC, d.id DESC LIMIT ?"))
        assertTrue(full.sql.indexOf("d.category = ?") < full.sql.indexOf("d.added_at >= ?"))
    }
}
