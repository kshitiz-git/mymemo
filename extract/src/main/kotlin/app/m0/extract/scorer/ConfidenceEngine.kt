package app.m0.extract.scorer

import app.m0.extract.model.ChecksumStatus
import app.m0.extract.model.EntityType

object ConfidenceEngine {

    data class Threshold(
        val storeThreshold: Double,
        val confidentThreshold: Double
    )

    private val THRESHOLDS = mapOf(
        EntityType.GSTIN to Threshold(0.55, 0.75),
        EntityType.AADHAAR to Threshold(0.55, 0.75),
        EntityType.PAN to Threshold(0.70, 0.85),
        EntityType.IFSC to Threshold(0.65, 0.80),
        EntityType.ACCOUNT_NO to Threshold(0.80, 0.90),
        EntityType.DATE to Threshold(0.50, 0.70),
        EntityType.PHONE to Threshold(0.50, 0.70),
        EntityType.EMAIL to Threshold(0.50, 0.70),
        EntityType.GENERIC_POLICY to Threshold(0.65, 0.80)
    )

    fun calculateConfidence(
        checksumStatus: ChecksumStatus,
        contextScore: Double,
        ocrBaseConfidence: Double = 1.0,
        wasRepaired: Boolean = false,
        candidateCountForType: Int = 1,
        corroborationScore: Double = 0.0
    ): Double {
        val checksumComponent = when (checksumStatus) {
            ChecksumStatus.PASSED -> 1.0
            ChecksumStatus.NOT_APPLICABLE -> 0.5
            ChecksumStatus.FAILED -> 0.0
        }

        val ocrComponent = (ocrBaseConfidence - (if (wasRepaired) 0.20 else 0.0)).coerceIn(0.0, 1.0)
        val uniquenessComponent = when (candidateCountForType) {
            1 -> 1.0
            2 -> 0.7
            else -> (1.0 / candidateCountForType).coerceAtLeast(0.3)
        }
        val corroborationBonus = if (checksumStatus == ChecksumStatus.NOT_APPLICABLE) {
            0.05 * corroborationScore.coerceIn(0.0, 1.0)
        } else {
            0.0
        }

        val confidence = (0.45 * checksumComponent) +
                         (0.35 * contextScore) +
                         (0.15 * ocrComponent) +
                         (0.05 * uniquenessComponent) +
                         corroborationBonus

        return (confidence * 100.0).toInt() / 100.0
    }

    fun isStoreAllowed(type: EntityType, checksumStatus: ChecksumStatus, confidence: Double): Boolean {
        // Absolute structural rule: A failed checksum is NEVER stored
        if (checksumStatus == ChecksumStatus.FAILED) return false

        val threshold = THRESHOLDS[type]?.storeThreshold ?: 0.55
        return confidence >= threshold
    }

    fun isConfident(type: EntityType, confidence: Double): Boolean {
        val threshold = THRESHOLDS[type]?.confidentThreshold ?: 0.75
        return confidence >= threshold
    }
}
