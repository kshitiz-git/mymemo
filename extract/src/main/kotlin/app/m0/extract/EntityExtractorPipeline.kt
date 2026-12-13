package app.m0.extract

import app.m0.extract.extractor.BankAccountExtractor
import app.m0.extract.extractor.DateCandidate
import app.m0.extract.extractor.DateExtractor
import app.m0.extract.extractor.GenericPolicyExtractor
import app.m0.extract.extractor.PhoneEmailExtractor
import app.m0.extract.model.ChecksumStatus
import app.m0.extract.model.DateInterpretation
import app.m0.extract.model.EntityType
import app.m0.extract.model.ExtractedEntityResult
import app.m0.extract.model.OcrSpanConfidence
import app.m0.extract.normalizer.OcrNormalizer.SourceRange
import app.m0.extract.normalizer.OcrNormalizer
import app.m0.extract.reconcile.EntityReconciler
import app.m0.extract.scorer.ConfidenceEngine
import app.m0.extract.scorer.ContextScorer
import app.m0.extract.validator.AadhaarValidator
import app.m0.extract.validator.GstinValidator
import app.m0.extract.validator.IfscValidator
import app.m0.extract.validator.PanValidator

object EntityExtractorPipeline {

    private const val DATE_ASSOCIATION_MAX_DISTANCE = 120

    fun extract(
        rawText: String,
        pageNumber: Int? = null,
        ocrConfidence: Double = 1.0,
        ocrSpans: List<OcrSpanConfidence> = emptyList()
    ): List<ExtractedEntityResult> {
        val normalisedInput = OcrNormalizer.normalizeTextWithIndexMap(rawText)
        val normalisedText = normalisedInput.text
        val candidateEntities = mutableListOf<ExtractedEntityResult>()

        // 1. Extract Dates first for validFrom resolution
        val dates = DateExtractor.findCandidates(normalisedText)

        // Dates are stored entities as well as versioning metadata for nearby identifiers.
        dates.forEach { date ->
            val sourceRange = normalisedInput.sourceRange(date.charStart, date.charEnd)
            val interpretations = listOfNotNull(
                DateInterpretation(date.formatted, date.epochMs),
                date.alternateFormatted?.let { alternateValue ->
                    date.alternateEpochMs?.let { alternateEpochMs ->
                        DateInterpretation(alternateValue, alternateEpochMs)
                    }
                }
            )
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = ChecksumStatus.NOT_APPLICABLE,
                contextScore = if (date.isAmbiguous) 0.50 else 1.00,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                candidateCountForType = dates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.DATE, ChecksumStatus.NOT_APPLICABLE, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.DATE,
                        value = date.formatted,
                        valueMasked = null,
                        label = "Date",
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = ChecksumStatus.NOT_APPLICABLE.code,
                        validFrom = if (date.isAmbiguous) null else date.epochMs,
                        isDateAmbiguous = date.isAmbiguous,
                        dateInterpretations = interpretations
                    )
                )
            }
        }

        // 2. GSTIN Candidates
        val gstinCandidates = GstinValidator.findCandidates(normalisedText)
        gstinCandidates.forEach { gstin ->
            val sourceRange = normalisedInput.sourceRange(gstin.charStart, gstin.charEnd)
            val (contextScore, label) = ContextScorer.scoreContext(
                normalisedText, gstin.charStart, EntityType.GSTIN
            )
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = gstin.checksumStatus,
                contextScore = contextScore,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                wasRepaired = gstin.wasRepaired,
                candidateCountForType = gstinCandidates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.GSTIN, gstin.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.GSTIN,
                        value = gstin.normalised,
                        valueMasked = null,
                        label = label ?: "GSTIN",
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = gstin.checksumStatus.code,
                        validFrom = validFromNear(gstin.charStart, gstin.charEnd, dates)
                    )
                )
            }
        }

        // 3. PAN Candidates
        val panCandidates = PanValidator.findCandidates(normalisedText)
        panCandidates.forEach { pan ->
            val sourceRange = normalisedInput.sourceRange(pan.charStart, pan.charEnd)
            val (contextScore, label) = ContextScorer.scoreContext(
                normalisedText, pan.charStart, EntityType.PAN
            )
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = pan.checksumStatus,
                contextScore = contextScore,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                wasRepaired = pan.wasRepaired,
                candidateCountForType = panCandidates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.PAN, pan.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.PAN,
                        value = pan.normalised,
                        valueMasked = null,
                        label = label ?: "PAN",
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = pan.checksumStatus.code,
                        validFrom = validFromNear(pan.charStart, pan.charEnd, dates)
                    )
                )
            }
        }

        // 4. Aadhaar Candidates (STRICT PRIVACY: value = NULL, valueMasked = "XXXX XXXX 1234")
        val aadhaarCandidates = AadhaarValidator.findCandidates(normalisedText)
        aadhaarCandidates.forEach { aadhaar ->
            val sourceRange = normalisedInput.sourceRange(aadhaar.charStart, aadhaar.charEnd)
            val (contextScore, label) = ContextScorer.scoreContext(
                normalisedText, aadhaar.charStart, EntityType.AADHAAR
            )
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = aadhaar.checksumStatus,
                contextScore = contextScore,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                candidateCountForType = aadhaarCandidates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.AADHAAR, aadhaar.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.AADHAAR,
                        value = null, // FULL VALUE NEVER PERSISTED
                        valueMasked = aadhaar.maskedValue,
                        label = label ?: "Aadhaar (Masked)",
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = aadhaar.checksumStatus.code,
                        validFrom = validFromNear(aadhaar.charStart, aadhaar.charEnd, dates)
                    )
                )
            }
        }

        // 5. IFSC Candidates
        val ifscCandidates = IfscValidator.findCandidates(normalisedText)
        val hasStructurallyValidIfsc = ifscCandidates.isNotEmpty()
        ifscCandidates.forEach { ifsc ->
            val sourceRange = normalisedInput.sourceRange(ifsc.charStart, ifsc.charEnd)
            val (contextScore, label) = ContextScorer.scoreContext(
                normalisedText, ifsc.charStart, EntityType.IFSC
            )
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = ifsc.checksumStatus,
                contextScore = contextScore,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                wasRepaired = ifsc.wasRepaired,
                candidateCountForType = ifscCandidates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.IFSC, ifsc.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.IFSC,
                        value = ifsc.normalised,
                        valueMasked = null,
                        label = label ?: "IFSC",
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = ifsc.checksumStatus.code,
                        validFrom = validFromNear(ifsc.charStart, ifsc.charEnd, dates)
                    )
                )
            }
        }

        // 6. Bank Account Candidates (a nearby label is required; IFSC can corroborate it)
        val accountCandidates = BankAccountExtractor.findCandidates(
            normalisedText,
            hasIfscOnDocument = hasStructurallyValidIfsc
        )
        accountCandidates.forEach { acc ->
            val sourceRange = normalisedInput.sourceRange(acc.charStart, acc.charEnd)
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = acc.checksumStatus,
                contextScore = acc.contextScore,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                candidateCountForType = accountCandidates.size,
                // A label alone remains below the strict gate. The bounded bonus is
                // reserved for an immediate label plus a valid IFSC on this document.
                corroborationScore = if (
                    acc.contextScore == 1.0 && acc.hasIfscCorroboration
                ) 1.0 else 0.0
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.ACCOUNT_NO, acc.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.ACCOUNT_NO,
                        value = acc.normalised,
                        valueMasked = null,
                        label = acc.label,
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = acc.checksumStatus.code,
                        validFrom = validFromNear(acc.charStart, acc.charEnd, dates)
                    )
                )
            }
        }

        // 7. Generic Policy / Registration Candidates
        val policyCandidates = GenericPolicyExtractor.findCandidates(normalisedText)
        policyCandidates.forEach { policy ->
            val sourceRange = normalisedInput.sourceRange(policy.charStart, policy.charEnd)
            val confidence = ConfidenceEngine.calculateConfidence(
                checksumStatus = policy.checksumStatus,
                contextScore = 0.85,
                ocrBaseConfidence = ocrConfidenceFor(sourceRange, ocrSpans, ocrConfidence),
                candidateCountForType = policyCandidates.size
            )

            if (ConfidenceEngine.isStoreAllowed(EntityType.GENERIC_POLICY, policy.checksumStatus, confidence)) {
                candidateEntities.add(
                    ExtractedEntityResult(
                        type = EntityType.GENERIC_POLICY,
                        value = policy.normalised,
                        valueMasked = null,
                        label = policy.label,
                        page = pageNumber,
                        charStart = sourceRange.charStart,
                        charEnd = sourceRange.charEnd,
                        confidence = confidence,
                        checksumOk = policy.checksumStatus.code,
                        validFrom = validFromNear(policy.charStart, policy.charEnd, dates)
                    )
                )
            }
        }

        // 8. Phone and Email
        PhoneEmailExtractor.findPhones(normalisedText).forEach { phone ->
            val sourceRange = normalisedInput.sourceRange(phone.charStart, phone.charEnd)
            candidateEntities.add(
                ExtractedEntityResult(
                    type = EntityType.PHONE,
                    value = phone.normalised,
                    valueMasked = null,
                    label = "Mobile",
                    page = pageNumber,
                    charStart = sourceRange.charStart,
                    charEnd = sourceRange.charEnd,
                    confidence = 0.80,
                    checksumOk = -1,
                    validFrom = validFromNear(phone.charStart, phone.charEnd, dates)
                )
            )
        }

        PhoneEmailExtractor.findEmails(normalisedText).forEach { email ->
            val sourceRange = normalisedInput.sourceRange(email.charStart, email.charEnd)
            candidateEntities.add(
                ExtractedEntityResult(
                    type = EntityType.EMAIL,
                    value = email.normalised,
                    valueMasked = null,
                    label = "Email",
                    page = pageNumber,
                    charStart = sourceRange.charStart,
                    charEnd = sourceRange.charEnd,
                    confidence = 0.85,
                    checksumOk = -1,
                    validFrom = validFromNear(email.charStart, email.charEnd, dates)
                )
            )
        }

        // An ambiguous date cannot choose a valid_from value, but it is still provenance for a
        // nearby identifier. Keep both interpretations with the identifier so persistence can
        // answer why a value was left ambiguous instead of leaving the DATE row orphaned.
        return candidateEntities.map { entity ->
            if (entity.type == EntityType.DATE) {
                entity
            } else {
                entity.copy(
                    dateInterpretations = ambiguousDateInterpretationsNear(
                        entity.charStart,
                        entity.charEnd,
                        dates
                    )
                )
            }
        }
    }

    /**
     * OCR component for one candidate: the weakest recognised unit its characters overlap, so a
     * single misread digit cannot hide behind a high page average. Falls back to the page-level
     * value (1.0 for a text layer, the page score or a conservative default for OCR) when no unit
     * covers the candidate. See ENTITY_EXTRACTION_RULES.md section 6.
     */
    private fun ocrConfidenceFor(
        range: SourceRange,
        spans: List<OcrSpanConfidence>,
        pageConfidence: Double
    ): Double = spans.asSequence()
        .filter { it.charStart < range.charEnd && it.charEnd > range.charStart }
        .minOfOrNull { it.confidence.coerceIn(0.0, 1.0) }
        ?: pageConfidence

    private fun validFromNear(
        candidateStart: Int,
        candidateEnd: Int,
        dates: List<DateCandidate>
    ): Long? {
        return dates.asSequence()
            .filterNot { it.isAmbiguous }
            .map { date -> date to distanceBetween(candidateStart, candidateEnd, date.charStart, date.charEnd) }
            .filter { (_, distance) -> distance <= DATE_ASSOCIATION_MAX_DISTANCE }
            .minWithOrNull(
                compareBy<Pair<DateCandidate, Int>>(
                    { it.second },
                    { if (it.first.charEnd <= candidateStart) 0 else 1 },
                    { it.first.charStart }
                )
            )
            ?.first
            ?.epochMs
    }

    private fun ambiguousDateInterpretationsNear(
        candidateStart: Int,
        candidateEnd: Int,
        dates: List<DateCandidate>
    ): List<DateInterpretation> = dates.asSequence()
        .filter { it.isAmbiguous }
        .map { date -> date to distanceBetween(candidateStart, candidateEnd, date.charStart, date.charEnd) }
        .filter { (_, distance) -> distance <= DATE_ASSOCIATION_MAX_DISTANCE }
        .minWithOrNull(
            compareBy<Pair<DateCandidate, Int>>(
                { it.second },
                { if (it.first.charEnd <= candidateStart) 0 else 1 },
                { it.first.charStart }
            )
        )
        ?.first
        ?.let { date ->
            listOfNotNull(
                DateInterpretation(date.formatted, date.epochMs),
                date.alternateFormatted?.let { alternate ->
                    date.alternateEpochMs?.let { alternateEpoch -> DateInterpretation(alternate, alternateEpoch) }
                }
            )
        }
        .orEmpty()

    private fun distanceBetween(
        firstStart: Int,
        firstEnd: Int,
        secondStart: Int,
        secondEnd: Int
    ): Int = when {
        secondEnd <= firstStart -> firstStart - secondEnd
        secondStart >= firstEnd -> secondStart - firstEnd
        else -> 0
    }
}
