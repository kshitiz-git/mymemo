package app.m0.extract

import app.m0.extract.extractor.DateExtractor
import app.m0.extract.model.EntityType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The four plain-text documents in the repository's DDL folder carry no identifiers and exactly
 * three dated events. They are the standing "nothing to find" fixture: a regression that invents
 * an identifier or a date from running prose shows up here.
 */
class DdlFixtureTest {

    private fun ddlFiles(): List<File> {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "DDL").isDirectory) dir = dir.parentFile
        val root = dir ?: error("DDL folder not found above ${System.getProperty("user.dir")}")
        val files = File(root, "DDL")
            .listFiles { f -> f.extension == "txt" }
            .orEmpty()
            .sortedBy { it.name }
        check(files.size == 4) { "expected 4 DDL fixtures, found ${files.map { it.name }}" }
        return files
    }

    @Test
    fun `DDL documents yield exactly the three dated events`() {
        val found = ddlFiles().associate { file ->
            file.name to DateExtractor.findCandidates(file.readText(Charsets.UTF_8)).map { it.raw }
        }

        assertEquals(
            mapOf(
                "delhi_summer_weather_report_2026.txt" to listOf("May 28, 2026", "May 29, 2026"),
                "global_semiconductor_market_analysis.txt" to emptyList(),
                "himalayan_winter_climate_survey.txt" to listOf("January 16, 2026"),
                "india_macroeconomic_survey_fy26.txt" to emptyList()
            ),
            found
        )
    }

    @Test
    fun `DDL documents produce DATE entities only through the full pipeline`() {
        val entities = ddlFiles().flatMap {
            EntityExtractorPipeline.extract(it.readText(Charsets.UTF_8), pageNumber = 1)
        }

        assertEquals(setOf(EntityType.DATE), entities.map { it.type }.toSet())
        assertEquals(
            listOf("28 May 2026", "29 May 2026", "16 Jan 2026"),
            entities.map { it.value }
        )
    }
}
