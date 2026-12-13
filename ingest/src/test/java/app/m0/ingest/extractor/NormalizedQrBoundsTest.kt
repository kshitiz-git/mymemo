package app.m0.ingest.extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NormalizedQrBoundsTest {

    @Test
    fun `QR bounds are normalized against the bitmap passed to ML Kit`() {
        assertEquals(
            "{\"coordinateSpace\":\"normalized_v1\",\"left\":0.100000,\"top\":0.200000,\"right\":0.600000,\"bottom\":0.800000}",
            normalizedBoundsJson(
                left = 20,
                top = 20,
                right = 120,
                bottom = 80,
                bitmapWidth = 200,
                bitmapHeight = 100
            )
        )
    }

    @Test
    fun `degenerate QR bounds are not persisted`() {
        assertNull(normalizedBoundsJson(20, 20, 20, 80, 200, 100))
        assertNull(normalizedBoundsJson(0, 0, 1, 1, 0, 100))
    }
}
