package app.m0.eval

import app.m0.extract.EntityExtractorPipeline
import app.m0.extract.model.EntityType
import app.m0.extract.model.ExtractedEntityResult
import app.m0.extract.reconcile.EntityReconciler
import app.m0.extract.scorer.ConfidenceEngine
import app.m0.extract.validator.AadhaarValidator
import app.m0.extract.validator.GstinValidator
import app.m0.extract.validator.IfscValidator
import app.m0.extract.validator.PanValidator
import app.m0.intelligence.router.QueryRouter
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Checks the synthetic sample corpus against the real extractor, validators and router on the JVM,
 * so the sample is known to be self-consistent before a device ever runs it. What it cannot check
 * is Android SQLite retrieval; that is what the instrumented run is for.
 */
class SampleCorpusTest {

    private val sampleRoot = File("sample")
    private val manifest = EvalJson.parseManifest(File(sampleRoot, "manifest.json").readText(Charsets.UTF_8))
    private val queries = EvalJson.parseQueries(File(sampleRoot, "queries.json").readText(Charsets.UTF_8), manifest)

    private fun textOf(document: EvalDocument): String =
        if (document.kind == DocKind.MEMORY) document.text.orEmpty().trim()
        else File(sampleRoot, document.file.orEmpty()).readText(Charsets.UTF_8)

    /** What Pass A and `indexTextEntities` persist: one extraction, reconciled within the document. */
    private fun extract(document: EvalDocument): List<ExtractedEntityResult> =
        EntityExtractorPipeline.extract(textOf(document), pageNumber = null, ocrConfidence = 1.0)
            .fold(emptyList()) { reconciled, next -> EntityReconciler.reconcileEntities(reconciled, next) }

    private fun rows(entities: List<ExtractedEntityResult>): List<ExtractedRow> = entities.flatMap { entity ->
        buildList {
            add(ExtractedRow(entity.type, entity.value, entity.valueMasked))
            entity.dateInterpretations.forEach { add(ExtractedRow(EntityType.DATE, it.value, null)) }
        }
    }

    @Test
    fun `every sample document extracts exactly what its manifest lists`() {
        manifest.documents.forEach { document ->
            val result = ExtractionScoring.scoreDocument(document, rows(extract(document)))
            assertTrue(result.missing.isEmpty(), "${document.id}: missing ${result.missing.map { it.type }}")
            assertTrue(result.unexpected.isEmpty(), "${document.id}: unexpected ${result.unexpected.map { it.type }}")
            assertEquals(result.expectedSecondary, result.matchedSecondary, "${document.id}: date/phone/email")
        }
    }

    @Test
    fun `the decoy extracts nothing at all`() {
        val decoy = manifest.documents.single { it.bucket == "decoy" }
        assertTrue(extract(decoy).isEmpty(), "a decoy must contain no extractable entity")
    }

    @Test
    fun `identifiers in the sample and the example manifest are checksum valid`() {
        val all = listOf("sample/manifest.json", "manifest.example.json")
            .flatMap { EvalJson.parseManifest(File(it).readText(Charsets.UTF_8)).documents }
            .flatMap { it.entities }
        assertTrue(all.any { it.type == EntityType.GSTIN })
        all.forEach { entity ->
            when (entity.type) {
                EntityType.GSTIN -> assertTrue(GstinValidator.verifyChecksum(entity.value), "GSTIN checksum")
                EntityType.PAN -> assertTrue(PanValidator.isValidFormat(entity.value), "PAN format")
                EntityType.IFSC -> assertTrue(IfscValidator.isValidFormat(entity.value), "IFSC format")
                EntityType.AADHAAR -> assertTrue(
                    AadhaarValidator.isValidFormat(entity.value.filter(Char::isDigit)) &&
                        AadhaarValidator.verifyVerhoeff(entity.value.filter(Char::isDigit)),
                    "Aadhaar Verhoeff checksum"
                )
                else -> Unit
            }
        }
    }

    @Test
    fun `exact queries expect found only where the confidence gate lets the type reach it`() {
        val extractedByDocument = manifest.documents.associate { it.id to extract(it) }
        queries.queries.filter { it.section == Section.EXACT }.forEach { query ->
            val entity = extractedByDocument.getValue(query.expect.document!!)
                .firstOrNull { (it.value ?: it.valueMasked) == query.expect.value }
            assertNotNull(entity, "${query.id}: expected value not extracted from ${query.expect.document}")
            val expectedState =
                if (ConfidenceEngine.isConfident(entity!!.type, entity.confidence)) AnswerState.FOUND
                else AnswerState.AMBIGUOUS
            assertEquals(expectedState, query.state, "${query.id}: state for ${entity.type} at confidence ${entity.confidence}")
        }
    }

    @Test
    fun `history queries ask for a value that a later dated document supersedes`() {
        val validFrom = manifest.documents.flatMap { extract(it) }
            .filter { it.type != EntityType.DATE }
            .associate { (it.value ?: it.valueMasked) to it.validFrom }
        queries.queries.filter { it.section == Section.HISTORY }.forEach { query ->
            val old = validFrom[query.expect.value]
            val current = validFrom[query.expect.forbidValues.single()]
            assertNotNull(old, "${query.id}: old value has no date")
            assertNotNull(current, "${query.id}: current value has no date")
            assertTrue(old!! < current!!, "${query.id}: the old value must be older than the forbidden one")
        }
    }

    @Test
    fun `sample routes match the deterministic router`() {
        queries.queries.forEach { query ->
            assertEquals(query.route, QueryRouter.routeQuery(query.text).route.name, "${query.id}: ${query.text}")
        }
    }

    /**
     * RetrievalPipeline's keyword path ANDs every content word as a prefix (LocalKeywordFtsQuery),
     * so a topic or must-not query is only answered by a chunk holding all of them. This applies the
     * same rule to the sample text, so the expected answers do not rest on a guess.
     */
    @Test
    fun `topic and must-not queries match exactly the documents they expect`() {
        val tokensByDocument = manifest.documents.associate { document ->
            document.id to textOf(document).lowercase().split(NON_WORD).filter(String::isNotEmpty)
        }
        fun matching(query: EvalQuery): Set<String> {
            val terms = contentTerms(query.text)
            return tokensByDocument.filterValues { tokens -> terms.all { term -> tokens.any { it.startsWith(term) } } }.keys
        }
        queries.queries.filter { it.section == Section.MUST_NOT }.forEach { query ->
            assertTrue(matching(query).isEmpty(), "${query.id} must match no document, matched ${matching(query)}")
        }
        queries.queries
            .filter { it.section == Section.CROSS_SOURCE || it.section == Section.TYPED_MEMORY }
            .filter { QueryRouter.routeQuery(it.text).entityType == null }
            .forEach { query ->
                assertEquals(query.expect.expectedDocuments.toSet(), matching(query), "${query.id}: ${query.text}")
            }
    }

    private fun contentTerms(query: String): List<String> {
        val tokens = query.lowercase().split(NON_WORD).filter(String::isNotEmpty)
        val content = tokens.filterNot { it in FILLER }
        return content.ifEmpty { tokens }
    }

    private companion object {
        val NON_WORD = Regex("[^\\p{L}\\p{M}\\p{N}_]+")

        // Mirrors LocalKeywordFtsQuery.questionFiller (English part).
        val FILLER = setOf(
            "a", "an", "and", "are", "did", "do", "for", "from", "how", "i", "in", "is", "it", "me", "my", "of", "on",
            "please", "the", "to", "was", "what", "when", "where", "which", "with", "you", "your", "kya", "hai", "mera",
            "meri", "mujhe", "ka", "ki", "ke"
        )
    }
}
