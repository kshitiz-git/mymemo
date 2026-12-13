package app.m0.ingest.extractor

import android.net.Uri
import app.m0.ingest.model.ExtractedQrCode

object BarcodeScanHelper {

    fun parseBarcode(
        rawValue: String,
        boundsJson: String? = null,
        format: String = "QR_CODE"
    ): ExtractedQrCode {
        val trimmed = rawValue.trim()

        return if (trimmed.startsWith("upi://", ignoreCase = true)) {
            val uri = Uri.parse(trimmed)
            val payeeName = uri.getQueryParameter("pn") ?: uri.getQueryParameter("pa")
            ExtractedQrCode(
                format = format,
                rawValue = trimmed,
                parsedKind = "upi",
                parsedLabel = payeeName,
                boundsJson = boundsJson
            )
        } else if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            ExtractedQrCode(
                format = format,
                rawValue = trimmed,
                parsedKind = "url",
                parsedLabel = trimmed,
                boundsJson = boundsJson
            )
        } else {
            ExtractedQrCode(
                format = format,
                rawValue = trimmed,
                parsedKind = "text",
                parsedLabel = trimmed.take(30),
                boundsJson = boundsJson
            )
        }
    }
}
