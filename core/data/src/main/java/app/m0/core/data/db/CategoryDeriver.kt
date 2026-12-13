package app.m0.core.data.db

import app.m0.core.domain.model.Category
import app.m0.extract.model.EntityType
import app.m0.extract.model.ExtractedEntityResult

object CategoryDeriver {

    // Whole words only: a substring test filed "since", "medicine" and "vaccine" under Business
    // (via "cin") and "billion" under Bills (via "bill").
    private val BUSINESS_WORDS = Regex("""\bgst\s*reg|\bcin\b""")
    private val INSURANCE_WORDS = Regex("""\b(insurance|policy)\b""")
    private val BILL_WORDS = Regex("""\b(invoice|bills?|receipt|consumer\s*no)\b""")

    fun deriveCategory(
        entities: List<ExtractedEntityResult>,
        sourceKind: String,
        hasQrCode: Boolean = false,
        rawText: String = ""
    ): Category {
        val lowerText = rawText.lowercase()

        // 1. IDS
        if (entities.any { it.type == EntityType.PAN || it.type == EntityType.AADHAAR }) {
            return Category.IDs
        }

        // 2. BANK
        if (entities.any { it.type == EntityType.IFSC || it.type == EntityType.ACCOUNT_NO }) {
            return Category.Bank
        }

        // 3. BUSINESS
        if (entities.any { it.type == EntityType.GSTIN } || BUSINESS_WORDS.containsMatchIn(lowerText)) {
            return Category.Business
        }

        // 4. INSURANCE
        if (entities.any { it.type == EntityType.GENERIC_POLICY && it.label?.contains("POLICY") == true } ||
            INSURANCE_WORDS.containsMatchIn(lowerText)
        ) {
            return Category.Insurance
        }

        // 5. BILLS
        if (BILL_WORDS.containsMatchIn(lowerText)) {
            return Category.Bills
        }

        // 6. QR
        if (hasQrCode || entities.any { it.type == EntityType.QR }) {
            return Category.QR
        }

        // 7. NOTES
        if (sourceKind == "chat" || sourceKind == "manual") {
            return Category.Notes
        }

        return Category.Notes
    }
}
