package app.m0.intelligence.router

import app.m0.core.data.repository.fileTypeSqlPredicate
import app.m0.core.domain.model.FileType
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** One SQL statement and its bound arguments (strings, as `SQLiteDatabase.rawQuery` takes them). */
class FileSql(val sql: String, val args: List<String>) {
    override fun toString() = sql
}

/**
 * The SQL behind a [FileQuestion]. A "file" is a `documents` row the user imported (`source_kind =
 * 'file'`, the same test the importer uses to count files) and has not deleted; the notes M0 saves
 * from chat get a `documents` row too, with another `source_kind`, and are not files. The file type
 * comes from `mime_type` through the same predicate as the file-type chip, so the two always agree.
 *
 * Newest first means `added_at` (when M0 imported it), not the file's own modified time.
 */
object FileQuestionQueries {

    /** The longest list a chat answer shows. */
    const val LIST_LIMIT = 10

    /** Number of files matching [question]. [type] replaces the question's own type (for a breakdown). */
    fun count(question: FileQuestion, nowMs: Long, zone: ZoneId, type: FileType? = question.type): FileSql {
        val (where, args) = where(question, nowMs, zone, type)
        return FileSql("SELECT COUNT(*) FROM documents d WHERE $where", args)
    }

    /** The newest [limit] files matching [question]. */
    fun rows(question: FileQuestion, nowMs: Long, zone: ZoneId, limit: Int): FileSql {
        val (where, args) = where(question, nowMs, zone, question.type)
        return FileSql(
            "SELECT d.id, d.display_name, d.mime_type, d.size_bytes, d.page_count, d.added_at " +
                "FROM documents d WHERE $where ORDER BY d.added_at DESC, d.id DESC LIMIT ?",
            args + limit.toString()
        )
    }

    private fun where(question: FileQuestion, nowMs: Long, zone: ZoneId, type: FileType?): Pair<String, List<String>> {
        val args = ArrayList<String>()
        val sql = StringBuilder("d.deleted_at IS NULL AND d.source_kind = 'file'")
        question.category?.let {
            sql.append(" AND d.category = ?")
            args += it.name
        }
        question.period?.let {
            sql.append(" AND d.added_at >= ?")
            args += periodStart(it, nowMs, zone).toString()
        }
        sql.append(fileTypeSqlPredicate(type))
        return sql.toString() to args
    }

    /** First instant of [period] in [zone], as epoch milliseconds. Weeks start on Monday. */
    fun periodStart(period: FilePeriod, nowMs: Long, zone: ZoneId): Long {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val first = when (period) {
            FilePeriod.TODAY -> today
            FilePeriod.THIS_WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            FilePeriod.THIS_MONTH -> today.withDayOfMonth(1)
        }
        return first.atStartOfDay(zone).toInstant().toEpochMilli()
    }
}
