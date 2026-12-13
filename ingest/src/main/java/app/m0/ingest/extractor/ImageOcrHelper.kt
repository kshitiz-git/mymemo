package app.m0.ingest.extractor

import android.graphics.Bitmap

object ImageOcrHelper {

    const val MAX_DIMENSION_PX = 2048

    fun scaleForOcr(bitmap: Bitmap): Bitmap {
        val width = bitmap.width
        val height = bitmap.height

        if (width <= MAX_DIMENSION_PX && height <= MAX_DIMENSION_PX) {
            return bitmap
        }

        val scale = if (width > height) {
            MAX_DIMENSION_PX.toFloat() / width
        } else {
            MAX_DIMENSION_PX.toFloat() / height
        }

        val targetWidth = (width * scale).toInt()
        val targetHeight = (height * scale).toInt()

        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }
}
