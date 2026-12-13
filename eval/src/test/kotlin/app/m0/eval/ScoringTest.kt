package app.m0.eval

import app.m0.extract.model.EntityType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScoringTest {

    private val gstin = "27ABCPE1234F1ZB"
    private val oldGstin = "29ABCPE1234F1Z7"
    private val account = "50100999888777"

    private val manifest = Manifest(
        1,
        listOf(
            doc("d_gst", "docs/a.pdf"), doc("d_pan", "docs/b.jpg"), doc("d_qr", "docs/c.png"),
            doc("d_ins1", "docs/d.pdf"), doc("d_ins2", "docs/e.txt"), doc("m_note", null)
        )
    )

    private fun doc(id: String, file: String?) = EvalDocument(
        id = id,
        kind = if (file == null) DocKind.MEMORY else DocKind.FILE,
        file = file,
        text = if (file == null) "note" else null,
        category = null,
        bucket = null,
        entities = emptyList()
    )

    private fun query(
        section: Section,
        route: String,
        state: AnswerState,
        expect: Expect = Expect(),
        id: String = "q1"
    ) = EvalQuery(id, section, "text", route, state, expect)

    private fun found(value: String, docId: String? = "d_gst", page: Int? = null, qr: Boolean = false) =
        Candidate(docId, page, value, "LABEL", qr)

    private fun snap(state: AnswerState, route: String, vararg candidates: Candidate) =
        Snapshot(state, route, candidates.toList(), 2_000_000)

    @Test
    fun `exact value passes when route state value and document all match`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin, document = "d_gst")),
            snap(AnswerState.FOUND, "EXACT", found(gstin)), manifest
        )
        assertTrue(result.pass, result.reasons.toString())
        assertEquals(true, result.sectionOk)
        assertFalse(result.falseAnswer)
        assertEquals(2.0, result.latencyMs, 1e-9)
        assertEquals(Identifiers.shortHash(gstin), result.valueHash)
    }

    @Test
    fun `an amber single candidate with the right value is a right value in the wrong state`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = "ABCPE1234F")),
            snap(AnswerState.AMBIGUOUS, "EXACT", found("ABCPE1234F")), manifest
        )
        assertEquals(true, result.sectionOk)
        assertEquals(listOf("state_mismatch"), result.reasons)
        assertFalse(result.falseAnswer)
    }

    @Test
    fun `a wrong identifier is a false answer and fails the value`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin)),
            snap(AnswerState.FOUND, "EXACT", found(oldGstin)), manifest
        )
        assertEquals(false, result.sectionOk)
        assertTrue("value_mismatch" in result.reasons)
        assertTrue(result.falseAnswer)
    }

    @Test
    fun `two values where one is right is not a false answer but is not accurate`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin)),
            snap(AnswerState.AMBIGUOUS, "EXACT", found(gstin), found(oldGstin)), manifest
        )
        assertEquals(false, result.sectionOk)
        assertTrue("multiple_values" in result.reasons)
        assertFalse(result.falseAnswer)
    }

    @Test
    fun `nothing returned for an answerable query is no_answer`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin)),
            snap(AnswerState.NOT_FOUND, "EXACT"), manifest
        )
        assertEquals(listOf("state_mismatch", "no_answer"), result.reasons)
        assertEquals(false, result.sectionOk)
        assertFalse(result.falseAnswer)
    }

    @Test
    fun `route mismatch is reported separately from the answer`() {
        val result = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin)),
            snap(AnswerState.FOUND, "LOOKUP", found(gstin)), manifest
        )
        assertEquals(listOf("route_mismatch"), result.reasons)
        assertEquals(true, result.sectionOk)
        assertFalse(result.routeOk)
    }

    @Test
    fun `must-not-answer passes only on not found`() {
        val query = query(Section.MUST_NOT, "VAGUE", AnswerState.NOT_FOUND)
        val ok = Scoring.judge(query, snap(AnswerState.NOT_FOUND, "VAGUE"), manifest)
        assertTrue(ok.pass)
        assertEquals(true, ok.sectionOk)
        assertFalse(ok.falseAnswer)
    }

    @Test
    fun `must-not-answer that returns an identifier is a false answer`() {
        val query = query(Section.MUST_NOT, "EXACT", AnswerState.NOT_FOUND)
        val leaked = Scoring.judge(query, snap(AnswerState.AMBIGUOUS, "EXACT", found("ABCPE1234F")), manifest)
        assertEquals(false, leaked.sectionOk)
        assertTrue(leaked.falseAnswer)
        assertEquals(listOf("answered_not_found_expected", "identifier_returned"), leaked.reasons)
    }

    @Test
    fun `must-not-answer that returns plain text fails the gate but is not a wrong identifier`() {
        val query = query(Section.MUST_NOT, "VAGUE", AnswerState.NOT_FOUND)
        val text = Scoring.judge(
            query, snap(AnswerState.FOUND, "VAGUE", found("Remember my locker key is in the drawer")), manifest
        )
        assertEquals(false, text.sectionOk)
        assertFalse(text.falseAnswer)
        assertEquals(listOf("answered_not_found_expected", "text_returned"), text.reasons)
    }

    @Test
    fun `history fails when the current value comes back`() {
        val expect = Expect(value = oldGstin, forbidValues = listOf(gstin))
        val query = query(Section.HISTORY, "LOOKUP", AnswerState.FOUND, expect)
        val good = Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found(oldGstin)), manifest)
        assertEquals(true, good.sectionOk)
        val bad = Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found(gstin)), manifest)
        assertEquals(false, bad.sectionOk)
        assertTrue("forbidden_value" in bad.reasons)
        assertTrue(bad.falseAnswer)
    }

    @Test
    fun `provenance needs exactly the right documents and the page`() {
        val expect = Expect(documents = listOf("d_gst"), page = 2)
        val query = query(Section.PROVENANCE, "LOOKUP", AnswerState.FOUND, expect)
        assertEquals(true, Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found("x", "d_gst", 2)), manifest).sectionOk)

        val wrongPage = Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found("x", "d_gst", 1)), manifest)
        assertEquals(listOf("wrong_page"), wrongPage.reasons)

        val extra = Scoring.judge(
            query,
            snap(AnswerState.AMBIGUOUS, "LOOKUP", found("x", "d_gst", 2), found("y", "d_pan", 1)),
            manifest
        )
        assertTrue("wrong_document" in extra.reasons)
        assertEquals(false, extra.sectionOk)
    }

    @Test
    fun `object retrieval checks the document and usable qr bounds`() {
        val query = query(Section.OBJECT, "LOOKUP", AnswerState.FOUND, Expect(document = "d_qr", qr = true))
        assertEquals(true, Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found("c.png", "d_qr", qr = true)), manifest).sectionOk)
        val noBounds = Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found("c.png", "d_qr")), manifest)
        assertEquals(listOf("no_qr_bounds"), noBounds.reasons)
        val wrongDoc = Scoring.judge(query, snap(AnswerState.FOUND, "LOOKUP", found("a.pdf", "d_gst", qr = true)), manifest)
        assertEquals(listOf("wrong_document"), wrongDoc.reasons)
    }

    @Test
    fun `cross-source recall is the share of expected documents in the top eight`() {
        val expect = Expect(
            documents = listOf("d_ins1", "d_ins2", "d_pan"),
            forbidDocuments = listOf("d_qr"),
            minDocuments = 3,
            minFileTypes = 2
        )
        val query = query(Section.CROSS_SOURCE, "LOOKUP", AnswerState.AMBIGUOUS, expect)
        val result = Scoring.judge(
            query,
            snap(AnswerState.AMBIGUOUS, "LOOKUP", found("a", "d_ins1"), found("b", "d_ins2"), found("c", "d_qr")),
            manifest
        )
        assertEquals(2.0 / 3.0, result.recallAt8!!, 1e-9)
        assertEquals(
            listOf("recall_incomplete", "forbidden_document"),
            result.reasons
        )
        assertNull(result.sectionOk)

        val full = Scoring.judge(
            query,
            snap(AnswerState.AMBIGUOUS, "LOOKUP", found("a", "d_ins1"), found("b", "d_ins2"), found("c", "d_pan")),
            manifest
        )
        assertEquals(1.0, full.recallAt8!!, 1e-9)
        // d_ins1 pdf, d_ins2 text, d_pan image: three file types, three documents.
        assertTrue(full.pass, full.reasons.toString())
    }

    @Test
    fun `cross-source ignores documents past the eighth`() {
        val manifest = Manifest(1, (1..10).map { doc("d$it", "docs/$it.pdf") })
        val candidates = (1..10).map { found("v$it", "d$it") }.toTypedArray()
        val query = query(Section.CROSS_SOURCE, "LOOKUP", AnswerState.AMBIGUOUS, Expect(documents = listOf("d1", "d9")))
        val result = Scoring.judge(query, snap(AnswerState.AMBIGUOUS, "LOOKUP", *candidates), manifest)
        assertEquals(0.5, result.recallAt8!!, 1e-9)
    }

    @Test
    fun `typed memory needs the right memory and its text`() {
        val query = query(Section.TYPED_MEMORY, "VAGUE", AnswerState.FOUND, Expect(document = "m_note", valueContains = "25/11/2026"))
        assertEquals(true, Scoring.judge(query, snap(AnswerState.FOUND, "VAGUE", found("Meeting on 25/11/2026", "m_note")), manifest).sectionOk)
        val missing = Scoring.judge(query, snap(AnswerState.FOUND, "VAGUE", found("Meeting soon", "m_note")), manifest)
        assertEquals(listOf("value_mismatch"), missing.reasons)
    }

    @Test
    fun `percentile uses nearest rank`() {
        val sorted = (1..20).map { it.toDouble() }
        assertEquals(10.0, Scoring.percentile(sorted, 50.0), 1e-9)
        assertEquals(19.0, Scoring.percentile(sorted, 95.0), 1e-9)
        assertEquals(20.0, Scoring.percentile(sorted, 100.0), 1e-9)
        assertEquals(0.0, Scoring.percentile(emptyList(), 95.0), 1e-9)
    }

    @Test
    fun `identifier detection uses the project validators`() {
        assertTrue(gstin in Identifiers.find("Your GSTIN is $gstin."))
        assertTrue("ABCPE1234F" in Identifiers.find("PAN ABCPE1234F"))
        assertTrue("SBIN0001234" in Identifiers.find("IFSC SBIN0001234"))
        assertTrue(account in Identifiers.find("account $account"))
        // A GSTIN with a broken checksum is not accepted as an identifier.
        assertFalse("27ABCPE1234F1Z0" in Identifiers.find("27ABCPE1234F1Z0"))
        // Prose is not an identifier. The extractor's tolerant IFSC window reads "red notebook" as
        // one, which is why detection here uses strict tokens (this decides the hard gate).
        assertTrue(Identifiers.find("Remember my locker key is in the red notebook").isEmpty())
        assertTrue(Identifiers.find("Remember the office locker key is kept in the red notebook in the left drawer").isEmpty())
        assertTrue(Identifiers.find("SAMPLE CAFE Bill of supply Filter coffee 2 120.00 Total 215.00").isEmpty())
    }

    @Test
    fun `aadhaar is compared in its masked form`() {
        assertEquals("XXXX XXXX 0124", Identifiers.maskAadhaar("2345 6789 0124"))
        assertEquals("XXXX XXXX 0124", Identifiers.normalizeExpected("234567890124"))
        assertEquals("27ABCPE1234F1ZB", Identifiers.normalizeExpected("27ABCPE1234F1ZB"))
    }

    @Test
    fun `extraction precision penalises an unlisted identifier and recall a missing one`() {
        val document = EvalDocument(
            "d", DocKind.FILE, "docs/a.txt", null, null, null,
            listOf(
                ExpectedEntity(EntityType.GSTIN, gstin),
                ExpectedEntity(EntityType.AADHAAR, "2345 6789 0124"),
                ExpectedEntity(EntityType.DATE, "15/03/2026")
            )
        )
        val rows = listOf(
            ExtractedRow(EntityType.GSTIN, gstin, null),
            ExtractedRow(EntityType.AADHAAR, null, "XXXX XXXX 0124"),
            ExtractedRow(EntityType.PAN, "ABCPE1234F", null),
            ExtractedRow(EntityType.DATE, "15/03/2026", null)
        )
        val result = ExtractionScoring.scoreDocument(document, rows)
        assertEquals(2, result.expectedIdentifiers)
        assertEquals(2, result.matchedIdentifiers)
        assertEquals(3, result.extractedIdentifiers)
        assertEquals(1, result.unexpected.size)
        assertEquals(EntityType.PAN, result.unexpected.single().type)
        assertTrue(result.missing.isEmpty())
        assertEquals(1, result.expectedSecondary)
        assertEquals(1, result.matchedSecondary)

        val missed = ExtractionScoring.scoreDocument(document, rows.take(1))
        assertEquals(1, missed.missing.size)
        assertEquals(EntityType.AADHAAR, missed.missing.single().type)
    }

    @Test
    fun `qr bounds must describe a real rectangle`() {
        assertTrue(QrBounds.isUsable("""{"coordinateSpace":"normalized_v1","left":0.1,"top":0.2,"right":0.5,"bottom":0.6}"""))
        assertTrue(QrBounds.isUsable("""{"left":10,"top":20,"right":30,"bottom":40}"""))
        assertFalse(QrBounds.isUsable("""{"coordinateSpace":"normalized_v1","left":0.5,"top":0.2,"right":0.1,"bottom":0.6}"""))
        assertFalse(QrBounds.isUsable("""{"coordinateSpace":"normalized_v1","left":0.1,"top":0.2,"right":1.5,"bottom":0.6}"""))
        assertFalse(QrBounds.isUsable("not json"))
        assertFalse(QrBounds.isUsable(null))
    }

    // ---- report ----------------------------------------------------------------------------

    private fun report(vararg results: QueryResult, previous: PreviousRun? = null, extraction: List<DocExtraction> = emptyList()) =
        Report(
            RunMeta("2026-11-10 11:20", "a1b2c3d", "Test Phone (API 34)", "sample"),
            IngestSummary(2, emptyList(), 1_500),
            results.toList(),
            extraction,
            previous
        )

    @Test
    fun `the report never contains a value, only hashes`() {
        val secret = gstin
        val exact = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = secret), id = "q_a"),
            snap(AnswerState.FOUND, "EXACT", found(oldGstin)), manifest
        )
        val leak = Scoring.judge(
            query(Section.MUST_NOT, "EXACT", AnswerState.NOT_FOUND, id = "q_b"),
            snap(AnswerState.AMBIGUOUS, "EXACT", found(account)), manifest
        )
        val extraction = ExtractionScoring.scoreDocument(
            EvalDocument("d_gst", DocKind.FILE, "docs/a.pdf", null, null, null, listOf(ExpectedEntity(EntityType.GSTIN, secret))),
            listOf(ExtractedRow(EntityType.PAN, "ABCPE1234F", null))
        )
        val report = report(exact, leak, extraction = listOf(extraction))
        val output = report.toMarkdown() + report.toJson()
        listOf(secret, oldGstin, account, "ABCPE1234F").forEach { value ->
            assertFalse(value in output, "a value reached the report")
        }
        assertTrue(Identifiers.shortHash(oldGstin) in output)
        assertTrue("q_a" in output && "q_b" in output)
    }

    @Test
    fun `hard gates fail on a single false answer or a must-not failure`() {
        val clean = Scoring.judge(
            query(Section.MUST_NOT, "VAGUE", AnswerState.NOT_FOUND, id = "q_ok"),
            snap(AnswerState.NOT_FOUND, "VAGUE"), manifest
        )
        assertTrue(report(clean).hardGatesPassed)

        val leak = Scoring.judge(
            query(Section.MUST_NOT, "EXACT", AnswerState.NOT_FOUND, id = "q_leak"),
            snap(AnswerState.AMBIGUOUS, "EXACT", found(gstin)), manifest
        )
        val failing = report(clean, leak)
        assertFalse(failing.hardGatesPassed)
        assertFalse(failing.thresholdsPassed)
        val markdown = failing.toMarkdown()
        assertTrue("HARD GATES: FAIL" in markdown)
        assertTrue("FALSE ANSWER" in markdown)
        val falseAnswers = failing.metrics.single { it.key == "false_answers" }
        assertEquals(1, falseAnswers.numerator)
        assertEquals(2, falseAnswers.denominator)
    }

    @Test
    fun `sections without queries are not applicable and never fail`() {
        val onlyExact = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin)),
            snap(AnswerState.FOUND, "EXACT", found(gstin)), manifest
        )
        val report = report(onlyExact)
        assertEquals(Status.NA, report.metrics.single { it.key == "must_not_answer" }.status)
        assertEquals(Status.NA, report.metrics.single { it.key == "extraction_precision" }.status)
        assertTrue(report.thresholdsPassed)
    }

    @Test
    fun `a report round-trips into a previous run and flags regressions`() {
        val passing = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin), id = "q_1"),
            snap(AnswerState.FOUND, "EXACT", found(gstin)), manifest
        )
        val previous = EvalJson.parsePrevious(report(passing).toJson())
        assertEquals(true, previous.queryPass["q_1"])
        assertNotNull(previous.metrics["exact_value_accuracy"])
        assertEquals("2026-11-10 11:20", previous.runAt)

        val failing = Scoring.judge(
            query(Section.EXACT, "EXACT", AnswerState.FOUND, Expect(value = gstin), id = "q_1"),
            snap(AnswerState.FOUND, "EXACT", found(oldGstin)), manifest
        )
        val now = report(failing, previous = previous)
        assertEquals(listOf("q_1"), now.regressions.map { it.id })
        val markdown = now.toMarkdown()
        assertTrue("REGRESSIONS vs 2026-11-10 11:20" in markdown)
        assertTrue("-100% vs previous" in markdown)
    }
}
