package app.m0.ingest.extractor

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrReadingOrderTest {

    private fun line(text: String, left: Int, top: Int, height: Int = 30) = OcrLine(
        text = text, left = left, top = top, right = left + 200, bottom = top + height,
        elements = text.split(" ").map { OcrElement(it, 0.9f) }
    )

    @Test
    fun `a value printed beside its label lands on the label's line`() {
        // ML Kit's order on the made-up Aadhaar card: the label block first, then the value block.
        val blockOrder = listOf(
            line("Name:", 40, 100), line("Date of Birth:", 40, 150), line("Aadhaar No:", 40, 200),
            line("Rohan Suresh Mehta", 300, 102), line("14/03/1999", 300, 148), line("2345 6789 0124", 300, 203)
        )
        val ordered = orderByRows(blockOrder)
        assertEquals(
            "Name:  Rohan Suresh Mehta\nDate of Birth:  14/03/1999\nAadhaar No:  2345 6789 0124",
            ordered.text
        )
        // Words follow the text, so confidence spans are still found in order.
        assertEquals(listOf("Name:", "Rohan", "Suresh", "Mehta", "Date"), ordered.elements.take(5).map { it.text })
    }

    @Test
    fun `single-column text keeps its order`() {
        val lines = listOf(line("Dear Rohan,", 40, 100), line("I hope you are well.", 40, 140), line("Papa", 40, 180))
        assertEquals("Dear Rohan,\nI hope you are well.\nPapa", orderByRows(lines).text)
    }

    @Test
    fun `a photo tilted 3_5 degrees keeps each value beside its label`() {
        // Phone, 2026-11-27: on a hand-held photo of an ID card each value (260 px right of its label)
        // sits about 16 px higher, so plain row grouping read "31/07/2027 / Valid Till:".
        val tilt = -3.5
        val dy = (260 * Math.tan(Math.toRadians(tilt))).toInt() // about -16 px
        fun tilted(text: String, left: Int, top: Int) = line(text, left, top).copy(angle = tilt)
        val blockOrder = listOf(
            tilted("Enrollment No.:", 40, 200), tilted("Valid Till:", 40, 250 - 3),
            tilted("DIT2023CS0457", 300, 200 + dy), tilted("31/07/2027", 300, 250 - 3 + dy)
        )
        assertEquals("Enrollment No.:  DIT2023CS0457\nValid Till:  31/07/2027", orderByRows(blockOrder).text)
    }

    @Test
    fun `a level scan is not rotated`() {
        val lines = listOf(line("Name:", 40, 100).copy(angle = 0.3), line("Rohan", 300, 101).copy(angle = 0.3))
        assertEquals(0.0, pageSkewRadians(lines), 0.0)
        assertEquals("Name:  Rohan", orderByRows(lines).text)
    }

    @Test
    fun `confidence spans map onto the rebuilt text`() {
        val ordered = orderByRows(listOf(line("Roll No:", 40, 100), line("1234567", 300, 101)))
        val spans = OcrConfidenceMapper.map(ordered.text, ordered.elements).spans
        assertEquals(3, spans.size)
        assertEquals("1234567", ordered.text.substring(spans.last().charStart, spans.last().charEnd))
    }
}
