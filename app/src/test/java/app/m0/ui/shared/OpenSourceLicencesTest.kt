package app.m0.ui.shared

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Adding a library to the version catalogue without a licence entry fails this test. */
class OpenSourceLicencesTest {

    private fun catalogue(): File =
        listOf(File("../gradle/libs.versions.toml"), File("gradle/libs.versions.toml")).first { it.exists() }

    @Test
    fun `every library group in the version catalogue has a licence entry`() {
        val groups = Regex("""group\s*=\s*"([^"]+)"""").findAll(catalogue().readText())
            .map { it.groupValues[1] }
            .toSet()
        assertTrue("catalogue has no libraries?", groups.isNotEmpty())

        val covered = OPEN_SOURCE_NOTICES.flatMap { it.mavenGroups }
        val missing = groups.filterNot { group -> covered.any { group == it || group.startsWith("$it.") } }
        assertTrue("No licence entry for: $missing", missing.isEmpty())
    }

    @Test
    fun `every MIT or Apache entry ships its full licence text`() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        OPEN_SOURCE_NOTICES
            .filter { it.licence.contains("MIT") || it.licence.contains("Apache") }
            .forEach { notice ->
                assertTrue("${notice.name} has no licence text", notice.fullTextAssets.isNotEmpty())
            }
        OPEN_SOURCE_NOTICES.flatMap { it.fullTextAssets }.distinct().forEach { path ->
            val file = File(assets, path)
            assertTrue("missing asset $path", file.isFile)
            val text = file.readText()
            assertTrue("$path is not a licence text", "Permission is hereby granted" in text || "Apache License" in text)
        }
    }

    @Test
    fun `the native runtime and every entry name a licence`() {
        assertTrue(OPEN_SOURCE_NOTICES.any { it.name.contains("llama.cpp") && it.licence == "MIT" })
        assertTrue(OPEN_SOURCE_NOTICES.any { it.name.contains("PDFBox") && it.licence.contains("Apache") })
        assertTrue(OPEN_SOURCE_NOTICES.all { it.licence.isNotBlank() && it.detail.isNotBlank() })
    }
}
