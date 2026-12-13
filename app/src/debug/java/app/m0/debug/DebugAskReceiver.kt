package app.m0.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.m0.M0Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug builds only. `adb shell am broadcast -a app.m0.debug.ASK -p app.m0.personal --es q "..."`
 * asks one question through the real chat path in a throwaway chat, logs how long it took, then
 * deletes that chat. The stage times come from the normal "timing:" log lines. Not held with
 * goAsync (an answer outlives the broadcast timeout); keep M0 in the foreground while it runs.
 */
class DebugAskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val question = intent.getStringExtra("q")?.takeIf(String::isNotBlank) ?: return
        val app = context.applicationContext as? M0Application ?: return
        scope.launch {
            try {
                val chats = app.chatRepository
                val session = chats.createNewSession()
                val started = System.currentTimeMillis()
                val reply = chats.sendMessage(session, question)
                android.util.Log.i("DebugAsk", "answered in ${System.currentTimeMillis() - started}ms")
                // Only the evaluation copy, which holds made-up documents, logs what was answered.
                if (isEvalApp(context)) {
                    val (kind, text) = reply.answerPayload?.kindAndText() ?: ("none" to "")
                    val id = intent.getStringExtra("id").orEmpty()
                    android.util.Log.i("EvalAnswer", "id=$id kind=$kind text=${text.replace('\n', ' ')}")
                }
                chats.deleteSession(session, deletePreservedMemories = false)
            } catch (failure: Exception) {
                android.util.Log.w("DebugAsk", "debug question failed", failure)
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
