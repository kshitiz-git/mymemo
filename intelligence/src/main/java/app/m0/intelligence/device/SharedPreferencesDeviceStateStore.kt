package app.m0.intelligence.device

import android.content.SharedPreferences

/**
 * [DeviceStateStore] over SharedPreferences, already the persistence this app uses everywhere else.
 * `commit()` rather than `apply()`: `apply()` only queues the disk write, and the in-flight marker
 * is written right before the process may be SIGKILLed. Writes here are rare (a few per generation),
 * so call from a background thread, never from the main thread.
 */
class SharedPreferencesDeviceStateStore(
    private val preferences: SharedPreferences
) : DeviceStateStore {

    override fun get(key: String): String? = preferences.getString(key, null)

    override fun put(key: String, value: String?) {
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.commit()
    }
}
