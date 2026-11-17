package app.phraselock

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tiny persistent event log, so "it doesn't trigger" can be diagnosed from inside the app. */
object Diag {
    private const val MAX_LINES = 60
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("phraselock_diag", Context.MODE_PRIVATE)

    @Synchronized
    fun log(ctx: Context, msg: String) {
        Log.d("PhraseLock", msg)
        try {
            val prefs = sp(ctx)
            val lines = (prefs.getString("log", "") ?: "").split("\n").filter { it.isNotEmpty() }.toMutableList()
            lines.add(fmt.format(Date()) + "  " + msg)
            prefs.edit().putString("log", lines.takeLast(MAX_LINES).joinToString("\n")).apply()
        } catch (_: Exception) {
        }
    }

    /** Newest first. */
    @Synchronized
    fun read(ctx: Context): String {
        val raw = sp(ctx).getString("log", "") ?: ""
        val lines = raw.split("\n").filter { it.isNotEmpty() }
        return if (lines.isEmpty()) "(no events yet)" else lines.reversed().joinToString("\n")
    }

    @Synchronized
    fun clear(ctx: Context) {
        sp(ctx).edit().remove("log").apply()
    }
}
