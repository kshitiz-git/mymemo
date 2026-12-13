package app.m0.extract.reconcile

import app.m0.extract.model.ExtractedEntityResult

object EntityReconciler {

    fun reconcileEntities(
        existingEntities: List<ExtractedEntityResult>,
        newEntity: ExtractedEntityResult
    ): List<ExtractedEntityResult> {
        val results = existingEntities.toMutableList()
        val sameTypeItems = results.filter { it.type == newEntity.type }

        if (sameTypeItems.isEmpty()) {
            results.add(newEntity)
            return results
        }

        // 1. Same normalized value -> update confidence if higher
        val exactMatchIndex = results.indexOfFirst {
            it.type == newEntity.type && (it.value == newEntity.value || (it.value == null && it.valueMasked == newEntity.valueMasked))
        }
        if (exactMatchIndex != -1) {
            val existing = results[exactMatchIndex]
            if (newEntity.confidence > existing.confidence) {
                results[exactMatchIndex] = existing.copy(confidence = newEntity.confidence)
            }
            return results
        }

        // 2. Different value with dates comparison
        val newValidFrom = newEntity.validFrom
        if (newValidFrom != null) {
            var isNewest = true
            for (i in results.indices) {
                val item = results[i]
                if (item.type == newEntity.type) {
                    val itemDate = item.validFrom
                    if (itemDate != null && newValidFrom > itemDate) {
                        // Mark older item as superseded
                        results[i] = item.copy(isCurrent = false)
                    } else if (itemDate != null && newValidFrom < itemDate) {
                        isNewest = false
                    }
                }
            }
            results.add(newEntity.copy(isCurrent = isNewest))
        } else {
            // Both stay current (ambiguous)
            results.add(newEntity.copy(isCurrent = true))
        }

        return results
    }
}
