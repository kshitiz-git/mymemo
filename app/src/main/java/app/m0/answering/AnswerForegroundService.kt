package app.m0.answering

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.m0.M0Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps M0 at foreground-service priority while an answer is in progress (search, generation,
 * save), so Android's own cached-app freezer and CPU limits leave the answer running when the reader
 * leaves the app or the screen locks.
 *
 * Not enough on OnePlus (measured 2026-11-11, docs/03-intelligence/SPEED_PLAN.md): its Hans freezer
 * froze M0 about 12 s after HOME with the screen off, with this service running as `shortService`
 * and as `dataSync`, and with M0 on the battery-optimization allowlist. There the answer resumes
 * when the screen comes back on.
 *
 * Type `shortService`: the task is short and started by the reader, it needs no extra permission,
 * and Android gives it about 3 minutes. Answers take seconds; on a timeout the service stops and the
 * answer goes on as plain background work. The service stops itself when [AnswerKeepAlive.running]
 * reaches zero, never through `stopService`, so it cannot be stopped before `startForeground`.
 */
class AnswerForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var waiter: Job? = null
    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val keepAlive = (application as? M0Application)?.answerKeepAlive
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), foregroundType())
        } catch (refused: Exception) {
            // Android refused the foreground start (time limit or background start). Stop cleanly.
            Log.w(TAG, "Answer service could not enter the foreground: ${refused.javaClass.simpleName}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A foreground service keeps M0 out of the background freezer, but not the CPU awake: with
        // the screen off the phone can suspend mid-answer. The partial wake lock keeps the CPU on
        // for the answer only, and the timeout matches the shortService limit.
        if (wakeLock?.isHeld != true) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
        }
        if (keepAlive == null) {
            finish()
        } else if (waiter?.isActive != true) {
            waiter = scope.launch {
                keepAlive.running.first { it == 0 }
                finish()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 14: the shortService time limit is reached. */
    override fun onTimeout(startId: Int) {
        Log.w(TAG, "Answer service reached the shortService time limit")
        finish()
    }

    /** Android 15 and later call this one for every type. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Answer service reached the foreground time limit, type=$fgsType")
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun finish() {
        waiter?.cancel()
        waiter = null
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // A start delivered after the count reached zero keeps the service alive with a newer id.
        stopSelf(lastStartId)
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        } else {
            0
        }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "MyMemo answers", NotificationManager.IMPORTANCE_LOW)
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("MyMemo is answering on this device")
            .setContentText("Your answer will be ready in MyMemo")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "AnswerForegroundService"
        private const val NOTIFICATION_ID = 1003
        private const val CHANNEL_ID = "m0_answering"
        private const val WAKE_LOCK_TAG = "MyMemo:answer"
        /** The shortService limit is about 3 minutes; the lock never outlives it. */
        private const val WAKE_LOCK_TIMEOUT_MS = 3 * 60 * 1000L

        /** Returns false when Android refused the start; the answer still runs. */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, AnswerForegroundService::class.java))
            true
        } catch (refused: IllegalStateException) {
            // Android 12+: ForegroundServiceStartNotAllowedException when M0 is in the background.
            Log.w(TAG, "Answer service not started: ${refused.javaClass.simpleName}")
            false
        } catch (refused: SecurityException) {
            Log.w(TAG, "Answer service not started: ${refused.javaClass.simpleName}")
            false
        }
    }
}
