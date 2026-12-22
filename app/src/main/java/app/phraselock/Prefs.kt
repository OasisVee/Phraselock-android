package app.phraselock

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** All settings and stats, stored in plain SharedPreferences. */
class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("phraselock", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean): ReadWriteProperty<Any?, Boolean> =
        object : ReadWriteProperty<Any?, Boolean> {
            override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(key, def)
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
                sp.edit().putBoolean(key, value).apply()
            }
        }

    private fun int(key: String, def: Int): ReadWriteProperty<Any?, Int> =
        object : ReadWriteProperty<Any?, Int> {
            override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(key, def)
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
                sp.edit().putInt(key, value).apply()
            }
        }

    private fun long(key: String, def: Long): ReadWriteProperty<Any?, Long> =
        object : ReadWriteProperty<Any?, Long> {
            override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getLong(key, def)
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: Long) {
                sp.edit().putLong(key, value).apply()
            }
        }

    private fun str(key: String, def: String): ReadWriteProperty<Any?, String> =
        object : ReadWriteProperty<Any?, String> {
            override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getString(key, def) ?: def
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
                sp.edit().putString(key, value).apply()
            }
        }

    // --- master switch -------------------------------------------------
    var enabled by bool("enabled", false)

    // --- challenge rules -----------------------------------------------
    var requiredRepeats by int("required_repeats", 1)
    var caseInsensitive by bool("case_insensitive", false)
    var resetOnError by bool("reset_on_error", true)
    var keepCorrect by bool("keep_correct_on_error", false)
    var disablePaste by bool("disable_paste", false)
    var disableBackspace by bool("disable_backspace", false)
    var minDelaySeconds by int("min_delay_seconds", 0)
    var lockoutPerMistakeSeconds by int("lockout_per_mistake_seconds", 0)
    var maxAttempts by int("max_attempts", 0)
    var lockoutSeconds by int("lockout_seconds", 15)
    var difficulty by str("difficulty", "all")
    var difficultyWeighting by bool("difficulty_weighting", true)

    // --- look ------------------------------------------------------------
    var title by str("title", "Type to unlock")
    var themeIndex by int("theme_index", 0)
    var showStatsLine by bool("show_stats_line", true)
    var showRoundCounter by bool("show_round_counter", true)
    var showProgress by bool("show_progress", false)

    // --- schedule ----------------------------------------------------------
    var scheduleEnabled by bool("schedule_enabled", false)
    var scheduleDays by str("schedule_days", "0123456") // Mon=0 .. Sun=6
    var scheduleStart by str("schedule_start", "00:00")
    var scheduleEnd by str("schedule_end", "23:59")

    // --- safety -------------------------------------------------------------
    var emergencyConfirmations by int("emergency_confirmations", 2)
    var allowPauseFromNotification by bool("allow_pause_notification", true)
    var pausedUntil by long("paused_until", 0L)

    fun isPaused() = System.currentTimeMillis() < pausedUntil

    // --- stats ---------------------------------------------------------------
    var xp by int("xp", 0)
    var firstTryStreak by int("first_try_streak", 0)
    var completions by int("completions", 0)
    var lastPhrase by str("last_phrase", "")
    var shuffleSig by str("shuffle_sig", "")
    var shuffleOrder by str("shuffle_order", "")
    var shufflePos by int("shuffle_pos", 0)
    val level: Int get() = xp / 100

    fun resetStats() {
        xp = 0
        firstTryStreak = 0
        completions = 0
    }

    // --- phrases ---------------------------------------------------------------
    // The list can grow to thousands of entries, so the parsed result is cached (shared by every
    // Prefs instance) and only re-parsed when the stored JSON actually changes. Treat the returned
    // list as read-only; copy it before modifying.
    private class CachedPhrases(val raw: String, val list: List<PhraseItem>)

    private companion object {
        @Volatile var cachedPhrases: CachedPhrases? = null
    }

    var phrases: List<PhraseItem>
        get() {
            val raw = sp.getString("phrases_json", null) ?: return Phrases.DEFAULTS
            cachedPhrases?.let { if (it.raw == raw) return it.list }
            return try {
                val arr = JSONArray(raw)
                val out = ArrayList<PhraseItem>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val text = if (o.isNull("t")) "" else o.optString("t", "")
                    if (text.isNotBlank()) {
                        val cat = if (o.isNull("c")) "General" else o.optString("c", "General").ifEmpty { "General" }
                        val diff = if (o.isNull("d")) "normal" else o.optString("d", "normal").ifEmpty { "normal" }
                        out.add(PhraseItem(text, cat, diff))
                    }
                }
                val result: List<PhraseItem> = if (out.isEmpty()) Phrases.DEFAULTS else out
                cachedPhrases = CachedPhrases(raw, result)
                result
            } catch (e: Exception) {
                Phrases.DEFAULTS
            }
        }
        set(value) {
            val arr = JSONArray()
            value.forEach {
                arr.put(JSONObject().put("t", it.text).put("c", it.category).put("d", it.difficulty))
            }
            val json = arr.toString()
            sp.edit().putString("phrases_json", json).apply()
            cachedPhrases = if (value.isNotEmpty()) CachedPhrases(json, value.toList()) else null
        }

    // --- emergency password (PBKDF2, never stored in clear) --------------------
    val hasEmergencyPassword: Boolean get() = sp.getString("pw_hash", null) != null

    private fun hash(pw: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pw.toCharArray(), salt, 150_000, 256)).encoded

    /** Empty string removes the password. */
    fun setEmergencyPassword(pw: String) {
        if (pw.isEmpty()) {
            sp.edit().remove("pw_salt").remove("pw_hash").apply()
            return
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        sp.edit()
            .putString("pw_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pw_hash", Base64.encodeToString(hash(pw, salt), Base64.NO_WRAP))
            .apply()
    }

    fun verifyEmergencyPassword(pw: String): Boolean {
        val s = sp.getString("pw_salt", null) ?: return false
        val h = sp.getString("pw_hash", null) ?: return false
        return MessageDigest.isEqual(
            Base64.decode(h, Base64.NO_WRAP),
            hash(pw, Base64.decode(s, Base64.NO_WRAP))
        )
    }

    /** Returns Base64-encoded PBKDF2 (salt, hash) for backup, or null if no password is set. */
    fun emergencyPasswordBackup(): Pair<String, String>? {
        val s = sp.getString("pw_salt", null) ?: return null
        val h = sp.getString("pw_hash", null) ?: return null
        return s to h
    }

    fun restoreEmergencyPassword(saltB64: String, hashB64: String) {
        sp.edit()
            .putString("pw_salt", saltB64)
            .putString("pw_hash", hashB64)
            .apply()
    }
}
