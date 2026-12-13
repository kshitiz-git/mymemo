package app.m0.eval

import android.content.Context
import android.os.Build
import app.m0.core.data.db.M0DatabaseHelper
import app.m0.core.data.db.Schema
import app.m0.core.data.entitlement.PersonalBuildEntitlement
import app.m0.core.data.repository.SqliteMemoryRepository
import app.m0.extract.model.EntityType
import app.m0.ingest.engine.TwoPassIngestionEngine
import app.m0.intelligence.engine.RetrievalPipeline
import app.m0.intelligence.model.AnswerOutcome
import app.m0.intelligence.router.QueryRouter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * Ingests the corpus into a fresh database, asks every query through `RetrievalPipeline`, and
 * scores the answers. Retrieval is keyword/FTS only (no embedding model is loaded), which is what a
 * fresh install does; the semantic index is not exercised.
 *
 * Route is read from `QueryRouter` with the same alias table the pipeline loads, because
 * `processQuery` returns only the outcome. Exposing the decision from the pipeline would remove
 * that second lookup (see EVAL_GOLDEN_SET.md, "Hooks").
 */
class EvalRunner(
    private val context: Context,
    private val say: (String) -> Unit
) {

    fun run(
        corpusDir: File,
        queriesFile: File,
        previousFile: File?,
        build: String,
        corpusName: String,
        keepDatabase: Boolean = false
    ): Report {
        val manifest = EvalJson.parseManifest(File(corpusDir, "manifest.json").readText(Charsets.UTF_8))
        val queries = EvalJson.parseQueries(queriesFile.readText(Charsets.UTF_8), manifest)
        val previous = previousFile?.takeIf { it.isFile }?.let { file ->
            runCatching { EvalJson.parsePrevious(file.readText(Charsets.UTF_8)) }.getOrNull()
        }
        say("corpus ${manifest.documents.size} documents, ${queries.queries.size} queries")

        // The test package owns this database; the installed app's data is never opened.
        context.deleteDatabase(Schema.DB_NAME)
        val helper = M0DatabaseHelper(context)
        try {
            val meta = RunMeta(
                runAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date()),
                build = build,
                device = "${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})",
                corpus = corpusName
            )
            return runBlocking { evaluate(helper, manifest, queries, corpusDir, previous, meta) }
        } finally {
            helper.close()
            if (!keepDatabase) context.deleteDatabase(Schema.DB_NAME)
        }
    }

    private suspend fun evaluate(
        helper: M0DatabaseHelper,
        manifest: Manifest,
        queries: QuerySet,
        corpusDir: File,
        previous: PreviousRun?,
        meta: RunMeta
    ): Report {
        val engine = TwoPassIngestionEngine(helper, PersonalBuildEntitlement)
        val memories = SqliteMemoryRepository(helper).apply {
            entityIndexer = { database, documentId, chunkId, text, now ->
                engine.indexTextEntities(database, documentId, chunkId, text, now)
            }
        }
        val ingestor = CorpusIngestor(context, engine, memories)

        // 1. Ingest in manifest order. Order matters: a newer document supersedes an older value.
        val databaseIds = LinkedHashMap<String, Long>()
        val failures = mutableListOf<IngestFailure>()
        val ingestStart = System.nanoTime()
        manifest.documents.forEachIndexed { index, document ->
            say("ingest ${index + 1}/${manifest.documents.size} ${document.id}")
            try {
                databaseIds[document.id] = ingestor.ingest(document, corpusDir)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                failures += IngestFailure(document.id, failureCode(failure))
            }
        }
        val ingest = IngestSummary(
            documents = manifest.documents.size,
            failures = failures,
            totalMs = (System.nanoTime() - ingestStart) / 1_000_000
        )

        // 2. Extraction recall/precision. A document that failed to ingest scores zero extracted.
        val extraction = manifest.documents.map { document ->
            val rows = databaseIds[document.id]?.let { readEntities(helper, it) }.orEmpty()
            ExtractionScoring.scoreDocument(document, rows)
        }

        // 3. Queries.
        val manifestIdByDatabaseId = databaseIds.entries.associate { (manifestId, databaseId) -> databaseId to manifestId }
        val aliases = loadAliases(helper)
        val pipeline = RetrievalPipeline(helper)
        val results = queries.queries.mapIndexed { index, query ->
            say("query ${index + 1}/${queries.queries.size} ${query.id}")
            val route = QueryRouter.routeQuery(query.text, aliases).route.name
            val started = System.nanoTime()
            val outcome = pipeline.processQuery(query.text)
            val elapsed = System.nanoTime() - started
            Scoring.judge(query, snapshotOf(outcome, route, elapsed, manifestIdByDatabaseId), manifest)
        }
        return Report(meta, ingest, results, extraction, previous)
    }

    private fun snapshotOf(
        outcome: AnswerOutcome,
        route: String,
        nanos: Long,
        manifestIds: Map<Long, String>
    ): Snapshot {
        fun candidate(found: AnswerOutcome.Found) = Candidate(
            docId = manifestIds[found.documentId],
            page = found.page,
            value = found.value,
            label = found.label,
            hasQrBounds = QrBounds.isUsable(found.qrBoundsJson)
        )
        return when (outcome) {
            is AnswerOutcome.Found -> Snapshot(AnswerState.FOUND, route, listOf(candidate(outcome)), nanos)
            is AnswerOutcome.Ambiguous ->
                Snapshot(AnswerState.AMBIGUOUS, route, outcome.candidates.map(::candidate), nanos)
            is AnswerOutcome.NotFound -> Snapshot(AnswerState.NOT_FOUND, route, emptyList(), nanos)
        }
    }

    /** Same query as `RetrievalPipeline.loadPersistedAliases`, which is private. */
    private fun loadAliases(helper: M0DatabaseHelper): Map<String, String> =
        helper.readableDatabase.rawQuery("SELECT alias, type FROM entity_aliases", null).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val alias = cursor.getString(0)?.trim().orEmpty()
                    val type = cursor.getString(1)?.trim().orEmpty()
                    if (alias.isNotEmpty() && EntityType.entries.any { it.dbKey == type }) put(alias, type)
                }
            }
        }

    /** Every entity evidenced by this document, including values first seen in an earlier one. */
    private fun readEntities(helper: M0DatabaseHelper, documentId: Long): List<ExtractedRow> {
        val database = helper.readableDatabase
        val rows = mutableListOf<ExtractedRow>()
        val dateEntityIds = mutableListOf<Long>()
        database.rawQuery(
            """
            SELECT e.id, e.type, e.value, e.value_masked
            FROM entities e
            WHERE e.checksum_ok != 0
              AND e.id IN (SELECT entity_id FROM entity_sources WHERE document_id = ?)
            """.trimIndent(),
            arrayOf(documentId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val type = EntityType.entries.firstOrNull { it.dbKey == cursor.getString(1) } ?: continue
                rows += ExtractedRow(type, cursor.getString(2), cursor.getString(3))
                if (type == EntityType.DATE) dateEntityIds += cursor.getLong(0)
            }
        }
        // An ambiguous 03/04/2026 is stored once with both readings; either counts as found.
        dateEntityIds.forEach { entityId ->
            database.rawQuery(
                "SELECT value FROM entity_date_interpretations WHERE entity_id = ?",
                arrayOf(entityId.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) rows += ExtractedRow(EntityType.DATE, cursor.getString(0), null)
            }
        }
        return rows
    }

    private fun failureCode(failure: Throwable): String {
        val message = failure.message.orEmpty()
        return if (Regex("^[a-z_]{3,40}$").matches(message)) message else failure.javaClass.simpleName
    }
}
