package app.m0.ingest.extractor

import android.content.Context
import android.net.Uri
import app.m0.ingest.model.ExtractedDocument
import app.m0.ingest.model.ExtractedPage
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Lightweight, zero-dependency streaming extractor for Microsoft Office documents:
 * - Word (.docx)
 * - Excel (.xlsx)
 * - PowerPoint (.pptx)
 *
 * Uses standard SAX streaming parsers available across both Android and JVM runtimes,
 * ensuring fast, safe, zero-dependency local text extraction without memory overhead.
 */
object OfficeExtractionHelper {

    private const val MAX_ENTRY_BYTES = 10 * 1024 * 1024 // 10 MB per zipped entry guard

    fun isOfficeMimeType(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return lower.contains("wordprocessingml") ||
                lower.contains("spreadsheetml") ||
                lower.contains("presentationml") ||
                lower == "application/msword" ||
                lower == "application/vnd.ms-excel" ||
                lower == "application/vnd.ms-powerpoint"
    }

    suspend fun extractOfficeDocument(context: Context, uri: Uri, mimeType: String): ExtractedDocument {
        val lower = mimeType.lowercase()
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            when {
                lower.contains("wordprocessingml") || lower == "application/msword" -> extractDocx(stream)
                lower.contains("spreadsheetml") || lower == "application/vnd.ms-excel" -> extractXlsx(stream)
                lower.contains("presentationml") || lower == "application/vnd.ms-powerpoint" -> extractPptx(stream)
                else -> throw IllegalArgumentException("Unsupported office document format: $mimeType")
            }
        } ?: throw java.io.FileNotFoundException("Could not open office document URI: $uri")
    }

    /**
     * Extracts text from a DOCX (OpenXML Word) stream.
     */
    fun extractDocx(inputStream: InputStream): ExtractedDocument {
        val zip = ZipInputStream(inputStream)
        var entry = zip.nextEntry
        val paragraphs = mutableListOf<String>()

        while (entry != null) {
            if (entry.name == "word/document.xml") {
                val xmlBytes = readEntryBytes(zip)
                parseDocxXml(ByteArrayInputStream(xmlBytes), paragraphs)
                break
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }

        if (paragraphs.isEmpty()) {
            return ExtractedDocument(
                pages = listOf(ExtractedPage(pageNumber = 1, text = "", hasTextLayer = true)),
                totalPageCount = 1
            )
        }

        val pages = mutableListOf<ExtractedPage>()
        val currentBatch = StringBuilder()
        var pageNum = 1

        for (p in paragraphs) {
            if (currentBatch.length + p.length > 3000 && currentBatch.isNotEmpty()) {
                pages.add(ExtractedPage(pageNumber = pageNum++, text = currentBatch.toString().trim(), hasTextLayer = true))
                currentBatch.clear()
            }
            currentBatch.append(p).append("\n\n")
        }
        if (currentBatch.isNotEmpty()) {
            pages.add(ExtractedPage(pageNumber = pageNum, text = currentBatch.toString().trim(), hasTextLayer = true))
        }

        return ExtractedDocument(pages = pages, totalPageCount = pages.size)
    }

    /**
     * Extracts tabular text from an XLSX (OpenXML Excel) stream.
     */
    fun extractXlsx(inputStream: InputStream): ExtractedDocument {
        val zip = ZipInputStream(inputStream)
        val entries = mutableMapOf<String, ByteArray>()
        var entry = zip.nextEntry

        while (entry != null) {
            val name = entry.name
            if (name == "xl/sharedStrings.xml" || name.startsWith("xl/worksheets/sheet")) {
                entries[name] = readEntryBytes(zip)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let {
            parseSharedStrings(ByteArrayInputStream(it))
        } ?: emptyList()

        val sheetEntries = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }

        if (sheetEntries.isEmpty()) {
            return ExtractedDocument(
                pages = listOf(ExtractedPage(pageNumber = 1, text = "", hasTextLayer = true)),
                totalPageCount = 1
            )
        }

        val pages = mutableListOf<ExtractedPage>()
        sheetEntries.forEachIndexed { index, sheetName ->
            val sheetBytes = entries[sheetName] ?: return@forEachIndexed
            val sheetText = parseSheetXml(ByteArrayInputStream(sheetBytes), sharedStrings)
            if (sheetText.isNotBlank()) {
                pages.add(ExtractedPage(pageNumber = index + 1, text = sheetText, hasTextLayer = true))
            }
        }

        if (pages.isEmpty()) {
            pages.add(ExtractedPage(pageNumber = 1, text = "", hasTextLayer = true))
        }

        return ExtractedDocument(pages = pages, totalPageCount = pages.size)
    }

    /**
     * Extracts slides and presentation text from a PPTX (OpenXML PowerPoint) stream.
     */
    fun extractPptx(inputStream: InputStream): ExtractedDocument {
        val zip = ZipInputStream(inputStream)
        val entries = mutableMapOf<String, ByteArray>()
        var entry = zip.nextEntry

        while (entry != null) {
            val name = entry.name
            if (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) {
                entries[name] = readEntryBytes(zip)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }

        val slideEntries = entries.keys
            .sortedBy { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }

        if (slideEntries.isEmpty()) {
            return ExtractedDocument(
                pages = listOf(ExtractedPage(pageNumber = 1, text = "", hasTextLayer = true)),
                totalPageCount = 1
            )
        }

        val pages = mutableListOf<ExtractedPage>()
        slideEntries.forEachIndexed { index, slideName ->
            val slideBytes = entries[slideName] ?: return@forEachIndexed
            val slideText = parsePptxSlideXml(ByteArrayInputStream(slideBytes))
            pages.add(ExtractedPage(pageNumber = index + 1, text = slideText, hasTextLayer = true))
        }

        return ExtractedDocument(pages = pages, totalPageCount = pages.size)
    }

    private fun parseDocxXml(input: InputStream, outParagraphs: MutableList<String>) {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newSAXParser()
        val handler = object : DefaultHandler() {
            private val current = StringBuilder()
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "p" -> current.clear()
                    "t" -> inText = true
                    "tab" -> current.append('\t')
                    "br" -> current.append('\n')
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) current.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "t" -> inText = false
                    "p" -> {
                        val t = current.toString().trim()
                        if (t.isNotEmpty()) outParagraphs.add(t)
                    }
                }
            }
        }
        parser.parse(input, handler)
    }

    private fun parseSharedStrings(input: InputStream): List<String> {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newSAXParser()
        val strings = mutableListOf<String>()
        val handler = object : DefaultHandler() {
            private val current = StringBuilder()
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                if (tag == "si") current.clear()
                if (tag == "t") inText = true
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) current.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                if (tag == "t") inText = false
                if (tag == "si") strings.add(current.toString())
            }
        }
        parser.parse(input, handler)
        return strings
    }

    private fun parseSheetXml(input: InputStream, sharedStrings: List<String>): String {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newSAXParser()
        val sheetContent = StringBuilder()
        val handler = object : DefaultHandler() {
            private val rowCells = mutableListOf<String>()
            private val cellVal = StringBuilder()
            private var cellType: String? = null
            private var inValue = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "row" -> rowCells.clear()
                    "c" -> {
                        cellVal.clear()
                        cellType = attributes?.getValue("t")
                    }
                    "v", "t" -> inValue = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inValue) cellVal.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val raw = cellVal.toString()
                        val formatted = if (cellType == "s") {
                            val idx = raw.toIntOrNull()
                            if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else raw
                        } else raw
                        if (formatted.isNotBlank()) rowCells.add(formatted.trim())
                    }
                    "row" -> {
                        if (rowCells.isNotEmpty()) {
                            sheetContent.append(rowCells.joinToString("\t")).append("\n")
                        }
                    }
                }
            }
        }
        parser.parse(input, handler)
        return sheetContent.toString().trim()
    }

    private fun parsePptxSlideXml(input: InputStream): String {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newSAXParser()
        val slideContent = StringBuilder()
        val handler = object : DefaultHandler() {
            private val currentPara = StringBuilder()
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "p" -> currentPara.clear()
                    "t" -> inText = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) currentPara.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).substringAfterLast(':')
                when (tag) {
                    "t" -> inText = false
                    "p" -> {
                        val text = currentPara.toString().trim()
                        if (text.isNotEmpty()) slideContent.append(text).append("\n")
                    }
                }
            }
        }
        parser.parse(input, handler)
        return slideContent.toString().trim()
    }

    private fun readEntryBytes(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = zip.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_ENTRY_BYTES) {
                throw IllegalArgumentException("Office document component exceeds size limit of 10MB")
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
