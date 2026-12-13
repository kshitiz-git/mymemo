"""One-off patch (2026-11-27): group OCR lines into rows after undoing the photo's tilt.
Run from the repository root: python -I scripts/patch_ocr_deskew.py
"""
from pathlib import Path


def patch(path, pairs):
    p = Path(path)
    s = p.read_bytes().decode("utf-8")
    nl = "\r\n" if "\r\n" in s else "\n"
    for a, b in pairs:
        a, b = a.replace("\n", nl), b.replace("\n", nl)
        assert s.count(a) == 1, (path, a[:70])
        s = s.replace(a, b)
    p.write_bytes(s.encode("utf-8"))
    print("patched", path)


patch("ingest/src/main/java/app/m0/ingest/extractor/OcrReadingOrder.kt", [
    ("""package app.m0.ingest.extractor

/** One line ML Kit recognised, with its box in image pixels and its words in reading order. */
internal data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val elements: List<OcrElement>
)""", """package app.m0.ingest.extractor

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** One line ML Kit recognised, with its box in image pixels and its words in reading order. */
internal data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val elements: List<OcrElement>,
    /** Slope of the line in degrees, from ML Kit's corner points (negative = right end higher); 0 when unknown. */
    val angle: Double = 0.0,
    /** The line's own height from its corner points; the box height when unknown. */
    val lineHeight: Int = bottom - top
)"""),
    ("""internal fun orderByRows(lines: List<OcrLine>): OrderedOcrText {
    val rows = mutableListOf<MutableList<OcrLine>>()
    for (line in lines.sortedWith(compareBy({ it.top + it.bottom }, { it.left }))) {
        val anchor = rows.lastOrNull()?.first()
        val centre = (line.top + line.bottom) / 2
        if (anchor != null && centre in anchor.top..anchor.bottom) rows.last() += line else rows += mutableListOf(line)
    }
    val ordered = rows.map { row -> row.sortedBy(OcrLine::left) }""", """internal fun orderByRows(lines: List<OcrLine>): OrderedOcrText {
    // A photo taken by hand is never level. At 3.5 degrees the value printed 260 px right of its
    // label sits 16 px higher, outside the label's line, so the card read "31/07/2027 / Valid Till:"
    // and the expiry copy found no value (phone, 2026-11-27). Rows are therefore built on line
    // centres rotated back by the page's tilt, the median slope of its lines.
    val skew = pageSkewRadians(lines)
    val c = cos(skew)
    val s = sin(skew)
    class Placed(val line: OcrLine, val x: Double, val y: Double)
    val placed = lines.map { line ->
        val cx = (line.left + line.right) / 2.0
        val cy = (line.top + line.bottom) / 2.0
        Placed(line, cx * c + cy * s, -cx * s + cy * c)
    }
    val rows = mutableListOf<MutableList<Placed>>()
    for (p in placed.sortedWith(compareBy({ it.y }, { it.x }))) {
        val anchor = rows.lastOrNull()?.first()
        if (anchor != null && abs(p.y - anchor.y) <= anchor.line.lineHeight / 2.0) rows.last() += p else rows += mutableListOf(p)
    }
    val ordered = rows.map { row -> row.sortedBy { it.x }.map(Placed::line) }"""),
    ("""        elements = ordered.flatten().flatMap(OcrLine::elements)
    )
}""", """        elements = ordered.flatten().flatMap(OcrLine::elements)
    )
}

/**
 * The page's tilt in radians: the median slope of lines long enough to measure (4+ characters),
 * or 0 when it is under half a degree (a level scan keeps exactly its old order) or over 20 degrees
 * (more likely a misread than a page held that crooked).
 */
internal fun pageSkewRadians(lines: List<OcrLine>): Double {
    val angles = lines.filter { it.text.length >= 4 }.map { it.angle }.sorted()
    if (angles.isEmpty()) return 0.0
    val median = angles[angles.size / 2]
    return if (abs(median) < 0.5 || abs(median) > 20.0) 0.0 else Math.toRadians(median)
}"""),
])

patch("ingest/src/main/java/app/m0/ingest/extractor/MlKitImageExtractor.kt", [
    ("""                OcrLine(
                    text = line.text,
                    left = box.left, top = box.top, right = box.right, bottom = box.bottom,
                    elements = line.elements.map { element -> OcrElement(element.text, element.confidence) }
                )""", """                // Corner points run clockwise from the text's top-left: 0 -> 1 is the top edge, 0 -> 3 the left edge.
                val corners = line.cornerPoints
                val tilted = corners != null && corners.size == 4
                OcrLine(
                    text = line.text,
                    left = box.left, top = box.top, right = box.right, bottom = box.bottom,
                    elements = line.elements.map { element -> OcrElement(element.text, element.confidence) },
                    angle = if (tilted) Math.toDegrees(
                        Math.atan2((corners!![1].y - corners[0].y).toDouble(), (corners[1].x - corners[0].x).toDouble())
                    ) else 0.0,
                    lineHeight = if (tilted) Math.hypot(
                        (corners!![3].x - corners[0].x).toDouble(), (corners[3].y - corners[0].y).toDouble()
                    ).toInt().coerceAtLeast(1) else box.bottom - box.top
                )"""),
])
