package app.m0.ingest.extractor

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OfficeExtractionHelperTest {

    @Test
    fun extractsDocxParagraphsAndPages() {
        val docXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:r><w:t>First paragraph with GSTIN 27AAAPL1234C1ZV</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:r><w:t>Second paragraph with PAN ABCDE1234F</w:t></w:r>
                    </w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = createZipStream(mapOf("word/document.xml" to docXml))
        val result = OfficeExtractionHelper.extractDocx(ByteArrayInputStream(zipBytes))

        assertEquals(1, result.pages.size)
        assertTrue(result.pages[0].text.contains("First paragraph with GSTIN 27AAAPL1234C1ZV"))
        assertTrue(result.pages[0].text.contains("Second paragraph with PAN ABCDE1234F"))
    }

    @Test
    fun extractsXlsxCellsAndSharedStrings() {
        val sharedStringsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="2" uniqueCount="2">
                <si><t>Company Name</t></si>
                <si><t>Acme Corporation</t></si>
            </sst>
        """.trimIndent()

        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheetData>
                    <row r="1">
                        <c r="A1" t="s"><v>0</v></c>
                        <c r="B1" t="s"><v>1</v></c>
                    </row>
                    <row r="2">
                        <c r="A2"><v>12345</v></c>
                    </row>
                </sheetData>
            </worksheet>
        """.trimIndent()

        val zipBytes = createZipStream(mapOf(
            "xl/sharedStrings.xml" to sharedStringsXml,
            "xl/worksheets/sheet1.xml" to sheetXml
        ))
        val result = OfficeExtractionHelper.extractXlsx(ByteArrayInputStream(zipBytes))

        assertEquals(1, result.pages.size)
        val text = result.pages[0].text
        assertTrue(text.contains("Company Name"))
        assertTrue(text.contains("Acme Corporation"))
        assertTrue(text.contains("12345"))
    }

    @Test
    fun extractsPptxSlideParagraphs() {
        val slideXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                <p:cSld>
                    <p:spTree>
                        <p:sp>
                            <p:txBody>
                                <a:p><a:r><a:t>Quarterly Financial Results</a:t></a:r></a:p>
                                <a:p><a:r><a:t>Net profit increased by 25%</a:t></a:r></a:p>
                            </p:txBody>
                        </p:sp>
                    </p:spTree>
                </p:cSld>
            </p:sld>
        """.trimIndent()

        val zipBytes = createZipStream(mapOf("ppt/slides/slide1.xml" to slideXml))
        val result = OfficeExtractionHelper.extractPptx(ByteArrayInputStream(zipBytes))

        assertEquals(1, result.pages.size)
        assertTrue(result.pages[0].text.contains("Quarterly Financial Results"))
        assertTrue(result.pages[0].text.contains("Net profit increased by 25%"))
    }

    private fun createZipStream(entries: Map<String, String>): ByteArray {
        val byteStream = ByteArrayOutputStream()
        ZipOutputStream(byteStream).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return byteStream.toByteArray()
    }
}
