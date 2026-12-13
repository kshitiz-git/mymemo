package app.m0.ingest.model

/** Durable, truthful state for the constrained Pass-B availability check. */
object PassBAvailabilityState {
    const val WAITING_FOR_CONSTRAINTS = "waiting_for_charging_and_idle"
    const val MODEL_UNAVAILABLE = "model_unavailable"
    const val NO_ELIGIBLE_DOCUMENTS = "no_eligible_documents"

    fun afterAvailabilityCheck(eligibleDocumentCount: Int): String =
        if (eligibleDocumentCount == 0) NO_ELIGIBLE_DOCUMENTS else MODEL_UNAVAILABLE
}
