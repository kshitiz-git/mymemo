package app.m0.data

import android.database.sqlite.SQLiteDatabase
import app.m0.core.domain.model.AnswerPayload
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SourceProvenance
import app.m0.intelligence.router.FileIntent
import app.m0.intelligence.router.FilePeriod
import app.m0.intelligence.router.FileQuestion
import app.m0.intelligence.router.FileQuestionQueries
import app.m0.intelligence.router.FileQuestionRouter
import app.m0.intelligence.router.FileSql
import java.time.ZoneId
import java.util.Locale

/** One imported file, as the "how many / list / latest" answers show it. */
internal data class FileRow(
    val id: Long,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val addedAt: Long
)

/**
 * "How many PDFs do I have", "list my documents", "latest bill", "files added this week": questions
 * about the files themselves, answered from the `documents` table in milliseconds. The question
 * grammar is [FileQuestionRouter], the SQL is [FileQuestionQueries]; this runs it and words the answer.
 *
 * Counts and lists are plain text bubbles. The latest file is a card with the file as its source, so
 * a tap opens it.
 */
internal object FileQuestions {

    /**
     * The answer, or null when [question] is not about the files or nothing can be said for sure. A
     * category ("Bills") is guessed from the words in a file, so an empty category is not "you have
     * none"; it is left to the normal answer.
     */
    fun answer(db: SQLiteDatabase, question: String, nowMs: Long, zone: ZoneId, locale: Locale): AnswerPayload? {
        val routed = FileQuestionRouter.route(question) ?: return null
        return when (routed.intent) {
            FileIntent.COUNT -> {
                val total = count(db, FileQuestionQueries.count(routed, nowMs, zone))
                if (total == 0 && routed.category != null) return null
                val byType = if (routed.type == null && total > 0) {
                    FileType.entries
                        .associateWith { count(db, FileQuestionQueries.count(routed, nowMs, zone, it)) }
                        .filterValues { it > 0 }
                } else {
                    emptyMap()
                }
                countAnswer(routed, total, byType)
            }
            FileIntent.LIST -> {
                val total = count(db, FileQuestionQueries.count(routed, nowMs, zone))
                if (total == 0 && routed.category != null) return null
                listAnswer(routed, total, rows(db, FileQuestionQueries.rows(routed, nowMs, zone, FileQuestionQueries.LIST_LIMIT)), zone, locale)
            }
            FileIntent.LATEST -> {
                val row = rows(db, FileQuestionQueries.rows(routed, nowMs, zone, 1)).firstOrNull()
                if (row == null && routed.category != null) return null
                latestAnswer(routed, row, zone, locale)
            }
        }
    }

    internal fun countAnswer(question: FileQuestion, total: Int, byType: Map<FileType, Int>): AnswerPayload {
        if (total == 0) return AnswerPayload.Conversation("You have no ${noun(question, 0)}.")
        val split = if (byType.size >= 2) {
            ": " + byType.entries.joinToString(", ") { (type, n) -> "$n ${typeLabel(type, n)}" }
        } else {
            ""
        }
        return AnswerPayload.Conversation("You have $total ${noun(question, total)}$split.")
    }

    internal fun listAnswer(
        question: FileQuestion,
        total: Int,
        rows: List<FileRow>,
        zone: ZoneId,
        locale: Locale
    ): AnswerPayload {
        if (total == 0 || rows.isEmpty()) return AnswerPayload.Conversation("You have no ${noun(question, 0)}.")
        val header = if (total > rows.size) {
            "Your ${rows.size} newest of $total ${noun(question, total)}:"
        } else {
            "You have $total ${noun(question, total)}:"
        }
        val lines = rows.mapIndexed { index, row ->
            val added = formatAddedDate(row.addedAt, zone, locale)
            "${index + 1}. ${row.name}" + if (added.isEmpty()) "" else ", $added"
        }
        return AnswerPayload.Conversation((listOf(header) + lines).joinToString("\n"))
    }

    internal fun latestAnswer(question: FileQuestion, row: FileRow?, zone: ZoneId, locale: Locale): AnswerPayload {
        if (row == null) return AnswerPayload.Conversation("You have no ${noun(question, 0)}.")
        val label = "LATEST " + (
            question.category?.let { "FILE IN ${it.displayName.uppercase(Locale.ROOT)}" }
                ?: when (question.type) {
                    null -> "FILE"
                    FileType.PDF -> "PDF"
                    FileType.Image -> "IMAGE"
                    FileType.Text -> "TEXT FILE"
                    FileType.Office -> "OFFICE DOCUMENT"
                }
            )
        return AnswerPayload.Found(
            entityLabel = label,
            value = row.name,
            source = SourceProvenance(
                documentId = "doc_${row.id}",
                filename = row.name,
                fileType = fileTypeOf(row.mimeType),
                fileSizeBytes = row.sizeBytes,
                addedDateFormatted = formatAddedDate(row.addedAt, zone, locale)
            ),
            // The newest file by type and date is exact; a category is a guess from the file's words.
            isConfirmed = question.category == null
        )
    }

    /** "files", "PDF files added this week", "files filed under Bills"; singular when [n] is 1. */
    internal fun noun(question: FileQuestion, n: Int): String {
        val one = n == 1
        val base = when (question.type) {
            null -> if (one) "file" else "files"
            FileType.PDF -> if (one) "PDF file" else "PDF files"
            FileType.Image -> if (one) "image" else "images"
            FileType.Text -> if (one) "text file" else "text files"
            FileType.Office -> if (one) "Office document" else "Office documents"
        }
        val under = question.category?.let { " filed under ${it.displayName}" }.orEmpty()
        val added = when (question.period) {
            null -> ""
            FilePeriod.TODAY -> " added today"
            FilePeriod.THIS_WEEK -> " added this week"
            FilePeriod.THIS_MONTH -> " added this month"
        }
        return base + under + added
    }

    private fun typeLabel(type: FileType, n: Int) = when (type) {
        FileType.PDF -> "PDF"
        FileType.Image -> if (n == 1) "image" else "images"
        FileType.Text -> "text"
        FileType.Office -> "Office"
    }

    /** Same mapping as the Memory tab's file rows. */
    internal fun fileTypeOf(mimeType: String): FileType = when {
        mimeType.contains("pdf", ignoreCase = true) -> FileType.PDF
        mimeType.startsWith("image/", ignoreCase = true) -> FileType.Image
        mimeType.contains("word", ignoreCase = true) ||
            mimeType.contains("excel", ignoreCase = true) ||
            mimeType.contains("powerpoint", ignoreCase = true) ||
            mimeType.contains("openxmlformats", ignoreCase = true) -> FileType.Office
        else -> FileType.Text
    }

    private fun count(db: SQLiteDatabase, sql: FileSql): Int =
        db.rawQuery(sql.sql, sql.args.toTypedArray()).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun rows(db: SQLiteDatabase, sql: FileSql): List<FileRow> =
        db.rawQuery(sql.sql, sql.args.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        FileRow(
                            id = cursor.getLong(0),
                            name = cursor.getString(1).orEmpty(),
                            mimeType = cursor.getString(2).orEmpty(),
                            sizeBytes = cursor.getLong(3),
                            addedAt = cursor.getLong(5)
                        )
                    )
                }
            }
        }
}
