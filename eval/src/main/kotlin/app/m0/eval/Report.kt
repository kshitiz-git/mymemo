package app.m0.eval

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class RunMeta(
    val runAt: String,
    val build: String,
    val device: String,
    val corpus: String
)

data class IngestFailure(val docId: String, val reason: String)

data class IngestSummary(val documents: Int, val failures: List<IngestFailure>, val totalMs: Long)

data class Latency(val count: Int, val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

data class Regression(val id: String, val section: Section, val reasons: List<String>)

/** The parts of an earlier `latest.json` needed to diff against it. */
data class PreviousRun(
    val runAt: String?,
    val metrics: Map<String, Double>,
    val queryPass: Map<String, Boolean>
)

/**
 * The finished evaluation. Rendering never includes an identifier value: only ids, section names,
 * failure codes, counts, timings and 8-character hashes.
 */
class Report(
    val meta: RunMeta,
    val ingest: IngestSummary,
    val queries: List<QueryResult>,
    val extraction: List<DocExtraction>,
    val previous: PreviousRun? = null
) {
    val metrics: List<Metric> = Metrics.compute(queries, extraction)

    /** `false_answers` and `must_not_answer` (EVAL_GOLDEN_SET.md: a single failure fails the evaluation). */
    val hardGatesPassed: Boolean get() = metrics.filter { it.hardGate }.none { it.status == Status.FAIL }

    /** Every metric that has a threshold met it, hard gates included. */
    val thresholdsPassed: Boolean get() = metrics.none { it.status == Status.FAIL }

    val latency: Map<String, Latency> = buildMap {
        put("all", latencyOf(queries))
        listOf("EXACT", "LOOKUP", "VAGUE").forEach { route ->
            queries.filter { it.routeActual.equals(route, ignoreCase = true) }
                .takeIf { it.isNotEmpty() }
                ?.let { put(route, latencyOf(it)) }
        }
    }

    val regressions: List<Regression> = previous?.let { prior ->
        queries.filter { !it.pass && prior.queryPass[it.id] == true }
            .map { Regression(it.id, it.section, it.reasons) }
    }.orEmpty()

    fun toJson(): String {
        val root = JsonObject()
        root.addProperty("schema", 1)
        root.addProperty("runAt", meta.runAt)
        root.addProperty("build", meta.build)
        root.addProperty("device", meta.device)
        root.addProperty("corpus", meta.corpus)
        root.add("gates", JsonObject().apply {
            addProperty("hardGatesPassed", hardGatesPassed)
            addProperty("thresholdsPassed", thresholdsPassed)
        })
        root.add("ingest", JsonObject().apply {
            addProperty("documents", ingest.documents)
            addProperty("totalMs", ingest.totalMs)
            add("failures", JsonArray().also { array ->
                ingest.failures.forEach { failure ->
                    array.add(JsonObject().apply {
                        addProperty("doc", failure.docId)
                        addProperty("reason", failure.reason)
                    })
                }
            })
        })
        root.add("metrics", JsonArray().also { array ->
            metrics.forEach { metric ->
                array.add(JsonObject().apply {
                    addProperty("key", metric.key)
                    addProperty("label", metric.label)
                    addProperty("numerator", metric.numerator)
                    addProperty("denominator", metric.denominator)
                    addProperty("value", metric.value)
                    addProperty("threshold", metric.threshold)
                    addProperty("hardGate", metric.hardGate)
                    addProperty("status", metric.status.name.lowercase())
                })
            }
        })
        root.add("latencyMs", JsonObject().apply {
            latency.forEach { (key, stats) ->
                add(key, JsonObject().apply {
                    addProperty("count", stats.count)
                    addProperty("p50", round2(stats.p50Ms))
                    addProperty("p95", round2(stats.p95Ms))
                    addProperty("max", round2(stats.maxMs))
                })
            }
        })
        root.add("queries", JsonArray().also { array ->
            queries.forEach { result ->
                array.add(JsonObject().apply {
                    addProperty("id", result.id)
                    addProperty("section", result.section.key)
                    addProperty("pass", result.pass)
                    addProperty("route", result.routeActual)
                    addProperty("routeExpected", result.routeExpected)
                    addProperty("state", result.stateActual.key)
                    addProperty("stateExpected", result.stateExpected.key)
                    addProperty("falseAnswer", result.falseAnswer)
                    addProperty("candidates", result.candidateCount)
                    addProperty("valueHash", result.valueHash)
                    addProperty("recallAt8", result.recallAt8)
                    addProperty("latencyMs", round2(result.latencyMs))
                    add("reasons", codes(result.reasons))
                })
            }
        })
        root.add("extraction", JsonArray().also { array ->
            extraction.forEach { doc ->
                array.add(JsonObject().apply {
                    addProperty("doc", doc.docId)
                    addProperty("expected", doc.expectedIdentifiers)
                    addProperty("matched", doc.matchedIdentifiers)
                    addProperty("extracted", doc.extractedIdentifiers)
                    add("missing", findings(doc.missing))
                    add("unexpected", findings(doc.unexpected))
                })
            }
        })
        root.add("regressions", JsonArray().also { array ->
            regressions.forEach { regression ->
                array.add(JsonObject().apply {
                    addProperty("id", regression.id)
                    addProperty("section", regression.section.key)
                    add("reasons", codes(regression.reasons))
                })
            }
        })
        return GSON.toJson(root) + "\n"
    }

    fun toMarkdown(): String = buildString {
        val build = meta.build.ifBlank { "unknown" }
        appendLine("MyMemo EVAL - ${meta.runAt}  ·  build $build  ·  ${meta.device}")
        appendLine(
            "corpus ${ingest.documents} docs · ${queries.size} queries · ingest ${formatDuration(ingest.totalMs)}" +
                " · ${ingest.failures.size} ingest failures"
        )
        appendLine()
        appendLine("```")
        metrics.forEach { appendLine(metricLine(it)) }
        appendLine("```")
        appendLine()
        appendLine(if (hardGatesPassed) "HARD GATES: pass" else "HARD GATES: FAIL")
        appendLine(if (thresholdsPassed) "THRESHOLDS: all met" else "THRESHOLDS: not all met")

        appendLine()
        appendLine("Latency (ms, one cold run per query; EXACT target p95 < 50)")
        appendLine("```")
        appendLine(String.format(Locale.ROOT, "%-8s %6s %9s %9s %9s", "route", "n", "p50", "p95", "max"))
        latency.forEach { (key, stats) ->
            appendLine(
                String.format(
                    Locale.ROOT, "%-8s %6d %9.1f %9.1f %9.1f", key, stats.count, stats.p50Ms, stats.p95Ms, stats.maxMs
                )
            )
        }
        appendLine("```")

        if (previous != null) {
            appendLine()
            appendLine("REGRESSIONS vs ${previous.runAt ?: "previous run"}")
            if (regressions.isEmpty()) appendLine("  none") else regressions.forEach {
                appendLine("  ${it.id}  ${it.section.key}  ${it.reasons.joinToString(", ")}")
            }
        }

        val failed = queries.filter { !it.pass }
        appendLine()
        appendLine("FAILED QUERIES (${failed.size} of ${queries.size})")
        if (failed.isEmpty()) appendLine("  none")
        failed.forEach { result ->
            val hash = result.valueHash?.let { "  value#$it" }.orEmpty()
            val leak = if (result.falseAnswer) "  FALSE ANSWER" else ""
            appendLine("  ${result.id}  ${result.section.key}  ${result.reasons.joinToString(", ")}$hash$leak")
        }

        val flawed = extraction.filter { it.missing.isNotEmpty() || it.unexpected.isNotEmpty() }
        appendLine()
        appendLine("EXTRACTION ISSUES (${flawed.size} of ${extraction.size} documents)")
        if (flawed.isEmpty()) appendLine("  none")
        flawed.forEach { doc ->
            val missing = doc.missing.joinToString(", ") { "${it.type.dbKey}#${it.hash}" }
            val unexpected = doc.unexpected.joinToString(", ") { "${it.type.dbKey}#${it.hash}" }
            if (missing.isNotEmpty()) appendLine("  ${doc.docId}  missing    $missing")
            if (unexpected.isNotEmpty()) appendLine("  ${doc.docId}  unexpected $unexpected")
        }

        if (ingest.failures.isNotEmpty()) {
            appendLine()
            appendLine("INGEST FAILURES")
            ingest.failures.forEach { appendLine("  ${it.docId}  ${it.reason}") }
        }
        appendLine()
        appendLine("Values never appear in this report: ids, failure codes and hashes only.")
    }

    private fun metricLine(metric: Metric): String {
        val fraction = if (metric.numerator != null) "${metric.numerator}/${metric.denominator}" else ""
        val percent = metric.value?.let(::percent) ?: "n/a"
        val symbol = when (metric.status) {
            Status.PASS -> "✅"
            Status.FAIL -> if (metric.hardGate) "⛔" else "🔴"
            Status.NA -> "—"
            Status.INFO -> "·"
        }
        val gate = if (metric.hardGate) "  HARD GATE" else ""
        val delta = previous?.metrics?.get(metric.key)?.let { before ->
            metric.value?.let { now ->
                val change = (now - before) * 100
                if (abs(change) >= 0.5) {
                    String.format(Locale.ROOT, "  %+.0f%% vs previous", change)
                } else {
                    ""
                }
            }
        }.orEmpty()
        return String.format(Locale.ROOT, "%-44s %9s %7s  %s%s%s", metric.label, fraction, percent, symbol, gate, delta)
    }

    private fun codes(list: List<String>) = JsonArray().also { array ->
        for (code in list) array.add(code)
    }

    private fun findings(list: List<Finding>) = JsonArray().also { array ->
        list.forEach { finding ->
            array.add(JsonObject().apply {
                addProperty("type", finding.type.dbKey)
                addProperty("hash", finding.hash)
            })
        }
    }

    private companion object {
        val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

        fun latencyOf(results: List<QueryResult>): Latency {
            val sorted = results.map { it.latencyMs }.sorted()
            return Latency(
                count = sorted.size,
                p50Ms = Scoring.percentile(sorted, 50.0),
                p95Ms = Scoring.percentile(sorted, 95.0),
                maxMs = sorted.lastOrNull() ?: 0.0
            )
        }

        fun round2(value: Double): Double = (value * 100).roundToInt() / 100.0

        fun percent(fraction: Double): String {
            val scaled = fraction * 100
            return if (abs(scaled - scaled.roundToInt()) < 1e-9) "${scaled.roundToInt()}%"
            else String.format(Locale.ROOT, "%.1f%%", scaled)
        }

        fun formatDuration(ms: Long): String = when {
            ms < 1_000 -> "${ms}ms"
            ms < 60_000 -> String.format(Locale.ROOT, "%.1fs", ms / 1000.0)
            else -> "${ms / 60_000}m${(ms % 60_000) / 1000}s"
        }
    }
}
