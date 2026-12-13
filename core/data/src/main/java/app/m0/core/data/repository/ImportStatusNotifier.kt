package app.m0.core.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A process-local invalidation signal only. Observers always re-query SQLite for their values;
 * this never stores or manufactures import progress.
 */
object ImportStatusNotifier {
    private val mutableChanges = MutableStateFlow(0L)
    val changes: StateFlow<Long> = mutableChanges

    fun notifyChanged() {
        mutableChanges.value = System.currentTimeMillis()
    }
}
