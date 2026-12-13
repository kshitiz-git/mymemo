package app.m0.core.data.memory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's memory settings, kept in a small SharedPreferences file like the onboarding flag.
 *
 * `learnFromChats` (default on): M0 may save facts it recognises in a message by rule, and the older
 * sentence-shape auto-save. Turning it off never blocks a "remember ..." command: the user asked for that.
 */
class MemoryPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val _learnFromChats = MutableStateFlow(prefs.getBoolean(KEY_LEARN_FROM_CHATS, true))
    val learnFromChats: StateFlow<Boolean> = _learnFromChats.asStateFlow()

    fun setLearnFromChats(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LEARN_FROM_CHATS, enabled).apply()
        _learnFromChats.value = enabled
    }

    private companion object {
        const val FILE = "m0_memory"
        const val KEY_LEARN_FROM_CHATS = "learn_from_chats"
    }
}
