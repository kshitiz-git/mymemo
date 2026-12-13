package app.m0.data

import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.intelligence.router.FileIntent
import app.m0.intelligence.router.FilePeriod
import app.m0.intelligence.router.FileQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** The words and cards of the file answers. Made-up file names only. */
class FileQuestionsTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val locale = Locale.ENGLISH

    private fun at(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun row(id: Long, name: String, mime: String = "application/pdf", added: Long = at(2026, 11, 10)) =
        FileRow(id = id, name = name, mimeType = mime, sizeBytes = 2048, addedAt = added)

    private fun text(payload: AnswerPayload) = (payload as AnswerPayload.Conversation).message

    @Test
    fun `nouns are singular for one and carry the type, category and period`() {
        assertEquals("files", FileQuestions.noun(FileQuestion(FileIntent.COUNT), 5))
        assertEquals("file", FileQuestions.noun(FileQuestion(FileIntent.COUNT), 1))
        assertEquals("PDF files", FileQuestions.noun(FileQuestion(FileIntent.COUNT, FileType.PDF), 0))
        assertEquals("image", FileQuestions.noun(FileQuestion(FileIntent.COUNT, FileType.Image), 1))
        assertEquals("images", FileQuestions.noun(FileQuestion(FileIntent.COUNT, FileType.Image), 3))
        assertEquals("text files", FileQuestions.noun(FileQuestion(FileIntent.COUNT, FileType.Text), 2))
        assertEquals("Office documents", FileQuestions.noun(FileQuestion(FileIntent.COUNT, FileType.Office), 2))
        assertEquals(
            "files filed under Bills added this week",
            FileQuestions.noun(FileQuestion(FileIntent.COUNT, category = Category.Bills, period = FilePeriod.THIS_WEEK), 4)
        )
        assertEquals("files added today", FileQuestions.noun(FileQuestion(FileIntent.COUNT, period = FilePeriod.TODAY), 2))
        assertEquals("files added this month", FileQuestions.noun(FileQuestion(FileIntent.COUNT, period = FilePeriod.THIS_MONTH), 2))
    }

    @Test
    fun `a count is one sentence, with the split by type when there are several types`() {
        val all = FileQuestion(FileIntent.COUNT)
        assertEquals("You have no files.", text(FileQuestions.countAnswer(all, 0, emptyMap())))
        assertEquals("You have 1 file.", text(FileQuestions.countAnswer(all, 1, mapOf(FileType.PDF to 1))))
        assertEquals(
            "You have 42 files: 30 PDF, 10 images, 2 text.",
            text(FileQuestions.countAnswer(all, 42, linkedMapOf(FileType.PDF to 30, FileType.Image to 10, FileType.Text to 2)))
        )
        assertEquals(
            "You have 7 files: 6 PDF, 1 image.",
            text(FileQuestions.countAnswer(all, 7, linkedMapOf(FileType.PDF to 6, FileType.Image to 1)))
        )
        assertEquals(
            "You have no PDF files.",
            text(FileQuestions.countAnswer(FileQuestion(FileIntent.COUNT, FileType.PDF), 0, emptyMap()))
        )
        assertEquals(
            "You have 12 PDF files.",
            text(FileQuestions.countAnswer(FileQuestion(FileIntent.COUNT, FileType.PDF), 12, emptyMap()))
        )
        assertEquals(
            "You have no files added this week.",
            text(FileQuestions.countAnswer(FileQuestion(FileIntent.COUNT, period = FilePeriod.THIS_WEEK), 0, emptyMap()))
        )
    }

    @Test
    fun `a list is numbered newest first with the date each file was added`() {
        val rows = listOf(
            row(3, "gas bill nov.pdf", added = at(2026, 11, 10)),
            row(2, "photo 2.jpg", mime = "image/jpeg", added = at(2026, 3, 12)),
            row(1, "notes.txt", mime = "text/plain", added = 0L)
        )
        val shown = text(FileQuestions.listAnswer(FileQuestion(FileIntent.LIST), 3, rows, zone, locale))

        assertEquals(
            "You have 3 files:\n1. gas bill nov.pdf, 10 Nov 2026\n2. photo 2.jpg, 12 Mar 2026\n3. notes.txt",
            shown
        )
    }

    @Test
    fun `a long list says how many are shown of how many`() {
        val rows = (1..10).map { row(it.toLong(), "file$it.pdf") }
        val shown = text(FileQuestions.listAnswer(FileQuestion(FileIntent.LIST, FileType.PDF), 25, rows, zone, locale))

        assertTrue(shown.startsWith("Your 10 newest of 25 PDF files:\n1. file1.pdf, 10 Nov 2026\n"))
        assertEquals(11, shown.lines().size)
    }

    @Test
    fun `an empty list says there are none`() {
        assertEquals(
            "You have no images added today.",
            text(FileQuestions.listAnswer(FileQuestion(FileIntent.LIST, FileType.Image, period = FilePeriod.TODAY), 0, emptyList(), zone, locale))
        )
    }

    @Test
    fun `the latest file is a card that names the file and opens it`() {
        val card = FileQuestions.latestAnswer(
            FileQuestion(FileIntent.LATEST, FileType.PDF), row(7, "water bill oct.pdf"), zone, locale
        ) as AnswerPayload.Found

        assertEquals("LATEST PDF", card.entityLabel)
        assertEquals("water bill oct.pdf", card.value)
        assertEquals("doc_7", card.source.documentId)
        assertEquals(FileType.PDF, card.source.fileType)
        assertEquals("10 Nov 2026", card.source.addedDateFormatted)
        assertEquals(2048L, card.source.fileSizeBytes)
        assertTrue(card.isConfirmed)
    }

    @Test
    fun `a category is a guess from the file's words, so its card is not marked confirmed`() {
        val card = FileQuestions.latestAnswer(
            FileQuestion(FileIntent.LATEST, category = Category.Bills), row(9, "scan0042.pdf"), zone, locale
        ) as AnswerPayload.Found

        assertEquals("LATEST FILE IN BILLS", card.entityLabel)
        assertFalse(card.isConfirmed)
    }

    @Test
    fun `no latest file says there are none`() {
        assertEquals(
            "You have no files.",
            text(FileQuestions.latestAnswer(FileQuestion(FileIntent.LATEST), null, zone, locale))
        )
    }

    @Test
    fun `a mime type maps to the same file type the Memory tab shows`() {
        assertEquals(FileType.PDF, FileQuestions.fileTypeOf("application/pdf"))
        assertEquals(FileType.Image, FileQuestions.fileTypeOf("image/jpeg"))
        assertEquals(FileType.Office, FileQuestions.fileTypeOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertEquals(FileType.Office, FileQuestions.fileTypeOf("application/msword"))
        assertEquals(FileType.Text, FileQuestions.fileTypeOf("text/plain"))
    }
}
