package app.m0.ingest.extractor

import app.m0.extract.model.OcrSpanConfidence

/** One recognised word-sized unit in reading order, as reported by the OCR engine. */
data class OcrElement(val text: String, val confidence: Float)

/** Page-level and per-unit OCR confidence. [pageConfidence] is null when the engine gave none. */
data class OcrConfidence(
    val pageConfidence: Double?,
    val spans: List<OcrSpanConfidence>
) {
    companion object {
        val NONE = OcrConfidence(pageConfidence = null, spans = emptyList())
    }
}

/**
 * Turns ML Kit Text Recognition's per-element confidence into the two values the pipeline uses.
 * ML Kit (text-recognition 16.0.1 via play-services-mlkit-text-recognition-common 19.1.0) exposes
 * Text.Line.getConfidence() and Text.Element.getConfidence(); this class is kept free of ML Kit
 * types so the mapping runs on the JVM.
 */
object OcrConfidenceMapper {

    /**
     * [elements] must be in the order ML Kit reports them (blocks, lines, words), which is the
     * order of [pageText]. Each element is located by searching forward from the end of the
     * previous match, so a repeated word cannot be attributed to an earlier occurrence. An
     * element that cannot be found is skipped: candidates that touch no span use the page value.
     *
     * If no element carries a positive, finite confidence the recognizer supplied none and the
     * result is [OcrConfidence.NONE] (a real 0.0 is only honoured once some other element on the
     * page proves the engine does report confidence).
     */
    fun map(pageText: String, elements: List<OcrElement>): OcrConfidence {
        val usable = elements.filter { it.text.isNotBlank() }
        if (usable.none { it.confidence.isFinite() && it.confidence > 0f }) return OcrConfidence.NONE

        val spans = ArrayList<OcrSpanConfidence>(usable.size)
        var cursor = 0
        var weightedTotal = 0.0
        var weight = 0
        for (element in usable) {
            if (!element.confidence.isFinite()) continue
            val confidence = element.confidence.toDouble().coerceIn(0.0, 1.0)
            weightedTotal += confidence * element.text.length
            weight += element.text.length

            val start = pageText.indexOf(element.text, cursor)
            if (start < 0) continue
            val end = start + element.text.length
            spans += OcrSpanConfidence(start, end, confidence)
            cursor = end
        }
        // Weighted by length so a long digit run counts for more than a stray one-character mark.
        val page = if (weight == 0) null else weightedTotal / weight
        return OcrConfidence(page, spans)
    }
}
