package app.m0.ingest.extractor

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
)

/** The page text rebuilt row by row, and its words in the same order as that text. */
internal data class OrderedOcrText(val text: String, val elements: List<OcrElement>)

/**
 * Puts recognised lines back into the order a person reads a form: top to bottom, and left to right
 * within a row.
 *
 * ML Kit returns text block by block. On a two-column card or form (label on the left, value on the
 * right) the labels form one block and the values another, so its text read "Name: / Date of
 * Birth: / ... / Rohan Suresh Mehta / 14/03/1999 / ...": every label far from its value, often in a
 * different chunk. On the made-up corpus this broke the Aadhaar, passport, marksheet and prescription
 * answers (phone, 2026-11-22). A line joins a row when its vertical centre lies inside the row's
 * first line, so a value printed beside its label lands on the label's line.
 *
 * Two columns of running prose would be interleaved line by line; personal documents are almost all
 * single-column text or label/value forms, where rows are the right order.
 */
internal fun orderByRows(lines: List<OcrLine>): OrderedOcrText {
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
    val ordered = rows.map { row -> row.sortedBy { it.x }.map(Placed::line) }
    return OrderedOcrText(
        // Two spaces between the pieces of one row keep a table's columns apart.
        text = ordered.joinToString("\n") { row -> row.joinToString("  ") { it.text } },
        elements = ordered.flatten().flatMap(OcrLine::elements)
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
}
