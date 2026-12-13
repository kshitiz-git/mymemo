package app.m0.eval

import app.m0.extract.model.EntityType
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EvalJsonTest {

    private fun message(block: () -> Unit): String =
        assertThrows(EvalFormatException::class.java) { block() }.message.orEmpty()

    private val manifestJson = """
        { "documents": [
            { "id": "d_a", "file": "docs/a.pdf", "entities": [ { "type": "gstin", "value": "27ABCPE1234F1ZB" } ] },
            { "id": "m_b", "memory": "remember x", "category": "Notes" }
        ] }
    """.trimIndent()

    private fun queryJson(body: String) = """{ "queries": [ $body ] }"""

    @Test
    fun `the example manifest and example queries parse`() {
        val manifest = EvalJson.parseManifest(File("manifest.example.json").readText(Charsets.UTF_8))
        val queries = EvalJson.parseQueries(File("queries.example.json").readText(Charsets.UTF_8), manifest)
        assertTrue(manifest.documents.any { it.kind == DocKind.MEMORY })
        assertTrue(manifest.documents.any { it.bucket == "decoy" && it.entities.isEmpty() })
        // Every section appears at least once in the example.
        assertEquals(Section.entries.toSet(), queries.queries.map { it.section }.toSet())
    }

    @Test
    fun `the sample corpus manifest and queries parse and its files exist`() {
        val manifest = EvalJson.parseManifest(File("sample/manifest.json").readText(Charsets.UTF_8))
        EvalJson.parseQueries(File("sample/queries.json").readText(Charsets.UTF_8), manifest)
        manifest.documents.filter { it.kind == DocKind.FILE }.forEach {
            assertTrue(File("sample", it.file!!).isFile, "missing sample file for ${it.id}")
        }
    }

    @Test
    fun `entity types are case-insensitive and file type comes from the extension`() {
        val manifest = EvalJson.parseManifest(manifestJson)
        assertEquals(EntityType.GSTIN, manifest.byId.getValue("d_a").entities.single().type)
        assertEquals("pdf", manifest.byId.getValue("d_a").fileType)
        assertEquals("memory", manifest.byId.getValue("m_b").fileType)
        assertEquals("Notes", manifest.byId.getValue("m_b").category)
    }

    @Test
    fun `a manifest document needs exactly one of file or memory`() {
        assertTrue("exactly one" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a" } ] }""")
        })
        assertTrue("exactly one" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a", "file": "x.txt", "memory": "y" } ] }""")
        })
    }

    @Test
    fun `manifest paths cannot leave the corpus`() {
        listOf("../secret.txt", "/etc/passwd", "docs/../../x.txt", "\\\\share\\\\x.txt").forEach { path ->
            val json = """{ "documents": [ { "id": "d_a", "file": "$path" } ] }"""
            assertTrue("relative path" in message { EvalJson.parseManifest(json) }, path)
        }
    }

    @Test
    fun `duplicate ids unknown types and empty values are rejected with the offending id`() {
        assertTrue("duplicate document id 'd_a'" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a", "file": "a.txt" }, { "id": "d_a", "file": "b.txt" } ] }""")
        })
        assertTrue("unknown type 'PASSPORT'" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a", "file": "a.txt", "entities": [ { "type": "PASSPORT", "value": "x" } ] } ] }""")
        })
        assertTrue("'value' is empty" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a", "file": "a.txt", "entities": [ { "type": "PAN", "value": " " } ] } ] }""")
        })
        assertTrue("QR codes are not entities" in message {
            EvalJson.parseManifest("""{ "documents": [ { "id": "d_a", "file": "a.png", "entities": [ { "type": "QR", "value": "x" } ] } ] }""")
        })
        assertTrue("not valid JSON" in message { EvalJson.parseManifest("{ nope") })
    }

    @Test
    fun `queries are validated against the manifest and their section`() {
        val manifest = EvalJson.parseManifest(manifestJson)
        val ok = EvalJson.parseQueries(
            queryJson(
                """{ "id": "q1", "section": "exact", "query": "gst", "route": "exact", "state": "found",
                     "expect": { "value": "27ABCPE1234F1ZB", "document": "d_a" } }"""
            ),
            manifest
        )
        assertEquals("EXACT", ok.queries.single().route)

        assertTrue("unknown document id 'd_zzz'" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "object", "query": "x", "route": "LOOKUP", "state": "found", "expect": { "document": "d_zzz" } }"""),
                manifest
            )
        })
        assertTrue("'expect.value' is required" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "exact", "query": "x", "route": "EXACT", "state": "found" }"""), manifest
            )
        })
        assertTrue("must be not_found" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "must_not", "query": "x", "route": "VAGUE", "state": "found" }"""), manifest
            )
        })
        assertTrue("belongs in section must_not" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "typed_memory", "query": "x", "route": "VAGUE", "state": "not_found", "expect": { "document": "m_b" } }"""),
                manifest
            )
        })
        assertTrue("unknown section 'bogus'" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "bogus", "query": "x", "route": "VAGUE", "state": "found" }"""), manifest
            )
        })
        assertTrue("'route' must be one of" in message {
            EvalJson.parseQueries(
                queryJson("""{ "id": "q1", "section": "must_not", "query": "x", "route": "SEARCH", "state": "not_found" }"""), manifest
            )
        })
        assertTrue("duplicate query id 'q1'" in message {
            val one = """{ "id": "q1", "section": "must_not", "query": "x", "route": "VAGUE", "state": "not_found" }"""
            EvalJson.parseQueries(queryJson("$one, $one"), manifest)
        })
    }

    @Test
    fun `a full aadhaar number in a query is masked on read`() {
        val manifest = EvalJson.parseManifest(manifestJson)
        val query = EvalJson.parseQueries(
            queryJson(
                """{ "id": "q1", "section": "exact", "query": "aadhaar", "route": "EXACT", "state": "found",
                     "expect": { "value": "2345 6789 0124" } }"""
            ),
            manifest
        ).queries.single()
        assertEquals("XXXX XXXX 0124", query.expect.value)
    }

    @Test
    fun `a previous report written by another tool is rejected cleanly`() {
        assertTrue("JSON" in message { EvalJson.parsePrevious("<html>") })
        assertTrue("JSON" in message { EvalJson.parsePrevious("{ truncated") })
    }
}
