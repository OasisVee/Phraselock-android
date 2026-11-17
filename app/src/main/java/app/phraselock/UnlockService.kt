package app.phraselock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date

/**
 * Foreground service that listens for ACTION_USER_PRESENT (sent when the keyguard is dismissed,
 * i.e. every unlock) and puts the typing challenge on screen as a full-screen overlay.
 *
 * ACTION_USER_PRESENT cannot be declared in the manifest on modern Android, so it has to be
 * registered at runtime from a long-lived component. That is why this is a foreground service.
 */
class UnlockService : Service() {

    companion object {
        const val ACTION_SHOW_NOW = "app.phraselock.SHOW_NOW"
        const val ACTION_PREVIEW = "app.phraselock.PREVIEW"
        const val ACTION_PAUSE = "app.phraselock.PAUSE"
        const val ACTION_REFRESH = "app.phraselock.REFRESH"
        const val EXTRA_MINUTES = "minutes"
        private const val CHANNEL = "status"
        private const val NOTIF_ID = 1
        private const val TAG = "PhraseLock"

        fun send(ctx: Context, action: String? = null, minutes: Int = 0) {
            val i = Intent(ctx, UnlockService::class.java)
            if (action != null) i.action = action
            if (minutes > 0) i.putExtra(EXTRA_MINUTES, minutes)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, UnlockService::class.java))
        }
    }

    private lateinit var prefs: Prefs
    private var overlay: LockOverlay? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) maybeShow(preview = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        when (intent?.action) {
            ACTION_PAUSE -> {
                val m = intent.getIntExtra(EXTRA_MINUTES, 15)
                prefs.pausedUntil = System.currentTimeMillis() + m * 60_000L
                dismissOverlay()
                refreshNotification()
            }
            ACTION_REFRESH -> {
                if (prefs.isPaused()) dismissOverlay()
                refreshNotification()
            }
            ACTION_SHOW_NOW -> maybeShow(preview = false)
            ACTION_PREVIEW -> maybeShow(preview = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        dismissOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------------------

    private fun maybeShow(preview: Boolean) {
        val existing = overlay
        if (existing != null) { existing.refocus(); return }
        if (!preview) {
            if (!prefs.enabled || prefs.isPaused() || !Schedule.within(prefs)) return
        }
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission missing; cannot show the challenge")
            refreshNotification()
            return
        }
        val o = LockOverlay(this, prefs, preview) { overlay = null }
        overlay = o
        o.show()
    }

    private fun dismissOverlay() {
        overlay?.hide()
        overlay = null
    }

    // --- notification ----------------------------------------------------------------

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Unlock watcher", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun startAsForeground() {
        ensureChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): android.app.Notification {
        val paused = prefs.isPaused()
        val text = when {
            !Settings.canDrawOverlays(this) -> "Grant “Display over other apps” in the app to enable the lock"
            paused -> "Paused until " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.pausedUntil))
            else -> "Watching for unlocks"
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_lock)
            .setContentTitle("PhraseLock")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (prefs.allowPauseFromNotification) {
            if (paused) {
                b.addAction(0, "Resume", actionIntent(ACTION_PAUSE, 0, 1))
            } else {
                b.addAction(0, "Pause 15 min", actionIntent(ACTION_PAUSE, 15, 2))
            }
        }
        return b.build()
    }

    private fun actionIntent(action: String, minutes: Int, code: Int): PendingIntent {
        val i = Intent(this, UnlockService::class.java).setAction(action)
        // "Resume" is a pause of 0 minutes, which ends the pause immediately.
        i.putExtra(EXTRA_MINUTES, minutes)
        return PendingIntent.getForegroundService(this, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
