package app.phraselock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the unlock watcher after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (!prefs.enabled) return
        // BOOT_COMPLETED arrives after the first unlock, so show the challenge right away
        // on boot (not on app updates).
        val showNow = intent.action == Intent.ACTION_BOOT_COMPLETED
        UnlockService.send(context, if (showNow) UnlockService.ACTION_SHOW_NOW else null)
    }
}
