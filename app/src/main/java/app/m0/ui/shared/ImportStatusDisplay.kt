package app.m0.ui.shared

import app.m0.core.domain.model.ImportStatusState

/** The words and the one action on the import status screen (SCREEN_INVENTORY X4). */
internal data class ImportStatusDisplay(
    /** "Reading 220 of 500" while the first pass runs, "Ready — 500 documents" once it is done. */
    val headline: String,
    /** "Getting smarter, 80/500", "Waiting for charger", or null when there is nothing more to say. */
    val detail: String?,
    /** True only while the second pass is held back by the charger. Shows "Run now anyway". */
    val canRunNow: Boolean,
    /** "3 skipped", or null when nothing failed. */
    val skippedSummary: String?
)

/** True when the second pass cannot run at all because no local model is installed for it. */
internal fun searchByMeaningUnavailable(status: ImportStatusState): Boolean =
    status.failedFiles.any { it.reason.contains("Local embedding model asset is not installed", ignoreCase = true) }

internal fun importStatusDisplay(status: ImportStatusState): ImportStatusDisplay {
    val total = status.passATotal
    val skipped = status.failedFiles.size.takeIf { it > 0 }?.let { "$it skipped" }

    if (!status.isPassACompleted) {
        return ImportStatusDisplay(
            headline = "Reading ${status.passACurrent} of $total",
            detail = null,
            canRunNow = false,
            skippedSummary = skipped
        )
    }
    if (total == 0) {
        return ImportStatusDisplay("No documents yet", null, false, skipped)
    }

    val headline = "Ready — $total ${if (total == 1) "document" else "documents"}"
    val unavailable = searchByMeaningUnavailable(status)
    val secondPassPending = status.passBTotal > 0 && !status.isPassBCompleted
    val detail = when {
        unavailable -> "Keyword search is ready. Search by meaning is off."
        secondPassPending && status.isPausedOnCharger -> "Waiting for charger"
        secondPassPending -> "Getting smarter, ${status.passBCurrent}/${status.passBTotal}"
        else -> null
    }
    return ImportStatusDisplay(
        headline = headline,
        detail = detail,
        canRunNow = secondPassPending && status.isPausedOnCharger && !unavailable,
        skippedSummary = skipped
    )
}
