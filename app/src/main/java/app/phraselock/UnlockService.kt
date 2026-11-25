package app.phraselock

import android.app.KeyguardManager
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date

/**
 * Foreground service that detects unlocks and puts the typing challenge on screen.
 *
 * Two independent detectors feed the same trigger:
 *  1. ACTION_USER_PRESENT (sent when the keyguard is dismissed).
 *  2. A fallback: on SCREEN_ON, poll KeyguardManager.isKeyguardLocked until it turns false.
 *     This also covers phones with no lock screen / swipe-only lock, where USER_PRESENT is unreliable.
 * Whichever fires first wins; the other is ignored for that screen-on cycle.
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

        fun send(ctx: Context, action: String? = null, minutes: Int = 0) {
            val i = Intent(ctx, UnlockService::class.java)
            if (action != null) i.action = action
            if (minutes > 0) i.putExtra(EXTRA_MINUTES, minutes)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Diag.log(ctx, "startForegroundService failed (${action ?: "start"}): ${e.javaClass.simpleName}")
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, UnlockService::class.java))
        }
    }

    private lateinit var prefs: Prefs
    private var overlay: LockOverlay? = null
    private val handler = Handler(Looper.getMainLooper())
    private var cycleHandled = false
    private var pollTicks = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_USER_PRESENT -> {
                    Diag.log(context, "USER_PRESENT received")
                    trigger("USER_PRESENT")
                }
                Intent.ACTION_SCREEN_ON -> {
                    Diag.log(context, "SCREEN_ON")
                    cycleHandled = false
                    startKeyguardPoll()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    Diag.log(context, "SCREEN_OFF")
                    cycleHandled = false
                    stopKeyguardPoll()
                }
            }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            val km = getSystemService(KeyguardManager::class.java)
            val locked = km.isKeyguardLocked
            if (pollTicks == 0) Diag.log(this@UnlockService, "keyguard locked=$locked at screen-on")
            if (!locked) {
                Diag.log(this@UnlockService, "keyguard unlocked (poll)")
                trigger("keyguard poll")
                return
            }
            if (++pollTicks > 300) { // ~2 minutes; USER_PRESENT is still the backup after that
                Diag.log(this@UnlockService, "keyguard poll gave up after 2 min")
                return
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // These are protected system broadcasts, so only the system can send them even when "exported".
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        Diag.log(this, "service created, receivers registered")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        Diag.log(this, "service started (action=${intent?.action ?: "none"})")
        if (intent == null && !prefs.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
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
            ACTION_SHOW_NOW -> {
                cycleHandled = true
                maybeShow(preview = false, source = "boot")
            }
            ACTION_PREVIEW -> maybeShow(preview = true, source = "preview")
        }
        if (!prefs.enabled && overlay == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Diag.log(this, "service destroyed")
        stopKeyguardPoll()
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        dismissOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------------------

    private fun startKeyguardPoll() {
        stopKeyguardPoll()
        pollTicks = 0
        handler.postDelayed(poll, 600) // let the keyguard state settle after the screen wakes
    }

    private fun stopKeyguardPoll() {
        handler.removeCallbacks(poll)
    }

    private fun trigger(source: String) {
        stopKeyguardPoll()
        val existing = overlay
        if (existing != null) {
            cycleHandled = true
            existing.refocus()
            return
        }
        if (cycleHandled) {
            Diag.log(this, "ignored $source (already handled for this unlock)")
            return
        }
        cycleHandled = true
        maybeShow(preview = false, source = source)
    }

    private fun maybeShow(preview: Boolean, source: String) {
        val existing = overlay
        if (existing != null) { existing.refocus(); return }
        if (!preview) {
            val why = when {
                !prefs.enabled -> "switch is off"
                prefs.isPaused() -> "paused"
                !Schedule.within(prefs) -> "outside schedule"
                else -> null
            }
            if (why != null) {
                Diag.log(this, "skipped ($source): $why")
                return
            }
        }
        if (!Settings.canDrawOverlays(this)) {
            Diag.log(this, "skipped ($source): 'Display over other apps' not granted")
            refreshNotification()
            return
        }
        Diag.log(this, "showing overlay ($source)")
        val o = LockOverlay(this, prefs, preview) {
            overlay = null
            if (!prefs.enabled) stopSelf()
        }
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
            !prefs.enabled -> "Previewing challenge"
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
