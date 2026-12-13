package app.m0.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.m0.M0Application
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug builds only. `adb shell am broadcast -a app.m0.debug.LATENCY -p app.m0.personal` logs how long
 * the reader's own last answers took (question to stored answer, the `latency_ms` M0 already keeps)
 * and which kind of answer each was, so slow answers can be diagnosed from real use. Numbers, kinds
 * and times only: never a question, an answer or any other text.
 */
class DebugLatencyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? M0Application ?: return
        val limit = intent.getIntExtra("limit", 100).coerceIn(1, 500)
        scope.launch {
            runCatching {
                val time = SimpleDateFormat("MM-dd HH:mm", Locale.US)
                app.dbHelper.readableDatabase.rawQuery(
                    "SELECT route, latency_ms, created_at FROM messages " +
                        "WHERE role = 'assistant' AND latency_ms IS NOT NULL ORDER BY created_at DESC LIMIT ?",
                    arrayOf(limit.toString())
                ).use { cursor ->
                    android.util.Log.i(TAG, "answers=${cursor.count}")
                    while (cursor.moveToNext()) {
                        val route = if (cursor.isNull(0)) "unknown" else cursor.getString(0)
                        android.util.Log.i(
                            TAG,
                            "at=${time.format(Date(cursor.getLong(2)))} route=$route ms=${cursor.getLong(1)}"
                        )
                    }
                }
            }.onFailure { android.util.Log.w(TAG, "latency read failed: ${it.javaClass.simpleName}") }
        }
    }

    private companion object {
        const val TAG = "DebugLatency"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
