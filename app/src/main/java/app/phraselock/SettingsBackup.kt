package app.phraselock

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Full JSON backup and restore for settings, phrases, stats, hashed password, and background. */
object SettingsBackup {

    const val FORMAT_ID = "phraselock-backup"
    private const val FORMAT_VERSION = 1
    private const val MAX_BACKGROUND_BYTES = 5 * 1024 * 1024 // 5 MB safety cap
    private const val BACKGROUND_FILE = "background.img"
    private const val BACKGROUND_TMP = "background.tmp"

    data class BackupData(
        val enabled: Boolean,
        val requiredRepeats: Int,
        val caseInsensitive: Boolean,
        val resetOnError: Boolean,
        val keepCorrect: Boolean,
        val disablePaste: Boolean,
        val disableBackspace: Boolean,
        val minDelaySeconds: Int,
        val lockoutPerMistakeSeconds: Int,
        val maxAttempts: Int,
        val lockoutSeconds: Int,
        val difficulty: String,
        val difficultyWeighting: Boolean,
        val title: String,
        val themeIndex: Int,
        val showStatsLine: Boolean,
        val showRoundCounter: Boolean,
        val showProgress: Boolean,
        val scheduleEnabled: Boolean,
        val scheduleDays: String,
        val scheduleStart: String,
        val scheduleEnd: String,
        val emergencyConfirmations: Int,
        val allowPauseFromNotification: Boolean,
        val xp: Int,
        val firstTryStreak: Int,
        val completions: Int,
        val lastPhrase: String,
        val phrases: List<PhraseItem>,
        val passwordSalt: String?,
        val passwordHash: String?,
        val backgroundBytes: ByteArray?,
    ) {
        val hasPassword: Boolean get() = passwordSalt != null && passwordHash != null
        val hasBackground: Boolean get() = backgroundBytes != null
    }

    sealed class ParseResult {
        data class Ok(val data: BackupData) : ParseResult()
        data class Error(val message: String) : ParseResult()
    }

    fun fileName(): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return "phraselock-backup-$day.json"
    }

    fun createExportIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/json"
        putExtra(Intent.EXTRA_TITLE, fileName())
    }

    /** Serializes all preferences, phrases, hashed emergency password, and optional background. */
    fun buildJson(ctx: Context, prefs: Prefs): String {
        val settings = JSONObject()
            .put("enabled", prefs.enabled)
            .put("required_repeats", prefs.requiredRepeats)
            .put("case_insensitive", prefs.caseInsensitive)
            .put("reset_on_error", prefs.resetOnError)
            .put("keep_correct_on_error", prefs.keepCorrect)
            .put("disable_paste", prefs.disablePaste)
            .put("disable_backspace", prefs.disableBackspace)
            .put("min_delay_seconds", prefs.minDelaySeconds)
            .put("lockout_per_mistake_seconds", prefs.lockoutPerMistakeSeconds)
            .put("max_attempts", prefs.maxAttempts)
            .put("lockout_seconds", prefs.lockoutSeconds)
            .put("difficulty", prefs.difficulty)
            .put("difficulty_weighting", prefs.difficultyWeighting)
            .put("title", prefs.title)
            .put("theme_index", prefs.themeIndex)
            .put("show_stats_line", prefs.showStatsLine)
            .put("show_round_counter", prefs.showRoundCounter)
            .put("show_progress", prefs.showProgress)
            .put("schedule_enabled", prefs.scheduleEnabled)
            .put("schedule_days", prefs.scheduleDays)
            .put("schedule_start", prefs.scheduleStart)
            .put("schedule_end", prefs.scheduleEnd)
            .put("emergency_confirmations", prefs.emergencyConfirmations)
            .put("allow_pause_notification", prefs.allowPauseFromNotification)

        val stats = JSONObject()
            .put("xp", prefs.xp)
            .put("first_try_streak", prefs.firstTryStreak)
            .put("completions", prefs.completions)
            .put("last_phrase", prefs.lastPhrase)

        val phrasesArr = JSONArray()
        prefs.phrases.forEach {
            phrasesArr.put(
                JSONObject()
                    .put("phrase", it.text)
                    .put("category", it.category)
                    .put("difficulty", it.difficulty)
            )
        }

        val root = JSONObject()
            .put("format", FORMAT_ID)
            .put("version", FORMAT_VERSION)
            .put("exported_at", System.currentTimeMillis())
            .put("settings", settings)
            .put("stats", stats)
            .put("phrases", phrasesArr)

        prefs.emergencyPasswordBackup()?.let { (salt, hash) ->
            root.put("emergency_password", JSONObject().put("salt", salt).put("hash", hash))
        }

        val bgFile = File(ctx.filesDir, BACKGROUND_FILE)
        if (bgFile.exists() && bgFile.length() in 1..MAX_BACKGROUND_BYTES.toLong()) {
            try {
                val bytes = bgFile.readBytes()
                root.put("background_image", Base64.encodeToString(bytes, Base64.NO_WRAP))
            } catch (_: Exception) {
                // Skip unreadable background so the rest of the backup still succeeds.
            }
        }

        return root.toString(2)
    }

    /** Writes a full backup to [uri]. Returns true on success. */
    fun writeToUri(ctx: Context, uri: Uri, prefs: Prefs): Boolean = try {
        val payload = buildJson(ctx, prefs).toByteArray(Charsets.UTF_8)
        val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: return false
        out.use { it.write(payload) }
        true
    } catch (_: Exception) {
        false
    }

    fun readAndParse(ctx: Context, uri: Uri): ParseResult = try {
        val stream = ctx.contentResolver.openInputStream(uri)
            ?: return ParseResult.Error("Could not open that file")
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseJson(text)
    } catch (_: Exception) {
        ParseResult.Error("Could not read that file")
    }

    fun parseJson(raw: String): ParseResult = try {
        val obj = JSONObject(raw.removePrefix("\uFEFF").trim())
        if (obj.optString("format", "") != FORMAT_ID) {
            ParseResult.Error("Not a PhraseLock backup file")
        } else {
            val s = obj.optJSONObject("settings") ?: JSONObject()
            val st = obj.optJSONObject("stats") ?: JSONObject()
            val phrases = parsePhrases(obj.optJSONArray("phrases"))

            val pwObj = obj.optJSONObject("emergency_password")
            val pwSalt = pwObj?.strOrNull("salt")
            val pwHash = pwObj?.strOrNull("hash")
            val validPw = if (pwSalt != null && pwHash != null) {
                val saltOk = runCatching { Base64.decode(pwSalt, Base64.NO_WRAP) }.getOrNull()?.isNotEmpty() == true
                val hashOk = runCatching { Base64.decode(pwHash, Base64.NO_WRAP) }.getOrNull()?.isNotEmpty() == true
                if (saltOk && hashOk) pwSalt to pwHash else null
            } else null

            val bgBytes = obj.strOrNull("background_image")?.let { b64 ->
                runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull()?.takeIf { bytes ->
                    bytes.size in 1..MAX_BACKGROUND_BYTES && isValidImage(bytes)
                }
            }

            val diff = s.strOr("difficulty", "all").lowercase()
            val validDiff = if (diff in Phrases.DIFFICULTIES) diff else "all"
            val days = s.strOr("schedule_days", "0123456").filter { it in '0'..'6' }.toSet().sorted().joinToString("")

            ParseResult.Ok(
                BackupData(
                    enabled = s.optBoolean("enabled", false),
                    requiredRepeats = s.optInt("required_repeats", 1).coerceIn(1, 20),
                    caseInsensitive = s.optBoolean("case_insensitive", false),
                    resetOnError = s.optBoolean("reset_on_error", true),
                    keepCorrect = s.optBoolean("keep_correct_on_error", false),
                    disablePaste = s.optBoolean("disable_paste", false),
                    disableBackspace = s.optBoolean("disable_backspace", false),
                    minDelaySeconds = s.optInt("min_delay_seconds", 0).coerceIn(0, 120),
                    lockoutPerMistakeSeconds = s.optInt("lockout_per_mistake_seconds", 0).coerceIn(0, 60),
                    maxAttempts = s.optInt("max_attempts", 0).coerceIn(0, 20),
                    lockoutSeconds = s.optInt("lockout_seconds", 15).coerceIn(5, 300),
                    difficulty = validDiff,
                    difficultyWeighting = s.optBoolean("difficulty_weighting", true),
                    title = s.strOr("title", "Type to unlock"),
                    themeIndex = s.optInt("theme_index", 0).coerceIn(0, Themes.all.lastIndex),
                    showStatsLine = s.optBoolean("show_stats_line", true),
                    showRoundCounter = s.optBoolean("show_round_counter", true),
                    showProgress = s.optBoolean("show_progress", false),
                    scheduleEnabled = s.optBoolean("schedule_enabled", false),
                    scheduleDays = days,
                    scheduleStart = validTime(s.strOr("schedule_start", "00:00"), "00:00"),
                    scheduleEnd = validTime(s.strOr("schedule_end", "23:59"), "23:59"),
                    emergencyConfirmations = s.optInt("emergency_confirmations", 2).coerceIn(0, 5),
                    allowPauseFromNotification = s.optBoolean("allow_pause_notification", true),
                    xp = st.optInt("xp", 0).coerceAtLeast(0),
                    firstTryStreak = st.optInt("first_try_streak", 0).coerceAtLeast(0),
                    completions = st.optInt("completions", 0).coerceAtLeast(0),
                    lastPhrase = st.strOr("last_phrase", ""),
                    phrases = phrases,
                    passwordSalt = validPw?.first,
                    passwordHash = validPw?.second,
                    backgroundBytes = bgBytes,
                )
            )
        }
    } catch (_: Exception) {
        ParseResult.Error("Backup file is invalid or corrupted")
    }

    /** Applies [data] to [prefs] and optional background storage. */
    fun apply(ctx: Context, prefs: Prefs, data: BackupData) {
        prefs.requiredRepeats = data.requiredRepeats
        prefs.caseInsensitive = data.caseInsensitive
        prefs.resetOnError = data.resetOnError
        prefs.keepCorrect = data.keepCorrect
        prefs.disablePaste = data.disablePaste
        prefs.disableBackspace = data.disableBackspace
        prefs.minDelaySeconds = data.minDelaySeconds
        prefs.lockoutPerMistakeSeconds = data.lockoutPerMistakeSeconds
        prefs.maxAttempts = data.maxAttempts
        prefs.lockoutSeconds = data.lockoutSeconds
        prefs.difficulty = data.difficulty
        prefs.difficultyWeighting = data.difficultyWeighting
        prefs.title = data.title
        prefs.themeIndex = data.themeIndex
        prefs.showStatsLine = data.showStatsLine
        prefs.showRoundCounter = data.showRoundCounter
        prefs.showProgress = data.showProgress
        prefs.scheduleEnabled = data.scheduleEnabled
        prefs.scheduleDays = data.scheduleDays
        prefs.scheduleStart = data.scheduleStart
        prefs.scheduleEnd = data.scheduleEnd
        prefs.emergencyConfirmations = data.emergencyConfirmations
        prefs.allowPauseFromNotification = data.allowPauseFromNotification

        prefs.xp = data.xp
        prefs.firstTryStreak = data.firstTryStreak
        prefs.completions = data.completions
        prefs.lastPhrase = data.lastPhrase

        if (data.phrases.isNotEmpty()) {
            prefs.phrases = data.phrases
        }

        if (data.passwordSalt != null && data.passwordHash != null) {
            prefs.restoreEmergencyPassword(data.passwordSalt, data.passwordHash)
        } else {
            prefs.setEmergencyPassword("")
        }

        val target = File(ctx.filesDir, BACKGROUND_FILE)
        if (data.backgroundBytes != null) {
            val tmp = File(ctx.filesDir, BACKGROUND_TMP)
            try {
                tmp.writeBytes(data.backgroundBytes)
                if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
            } catch (_: Exception) {
                // Keep existing background if write fails.
            } finally {
                tmp.delete()
            }
        } else {
            target.delete()
        }

        val canEnable = data.enabled && Settings.canDrawOverlays(ctx)
        prefs.enabled = canEnable
        if (canEnable) {
            UnlockService.send(ctx, UnlockService.ACTION_REFRESH)
        } else if (!data.enabled) {
            UnlockService.stop(ctx)
        }
    }

    private fun parsePhrases(arr: JSONArray?): List<PhraseItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<PhraseItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = if (!o.isNull("phrase")) o.optString("phrase", "").trim()
            else if (!o.isNull("text")) o.optString("text", "").trim()
            else ""
            if (text.isNotEmpty()) {
                val cat = o.strOr("category", "General").ifEmpty { "General" }
                val rawDiff = o.strOr("difficulty", "normal").lowercase()
                val diff = if (rawDiff in Phrases.DIFFICULTIES && rawDiff != "all") rawDiff else "normal"
                out.add(PhraseItem(text, cat, diff))
            }
        }
        return Phrases.dedupe(out)
    }

    private fun isValidImage(bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun validTime(s: String, fallback: String): String {
        val parts = s.split(":")
        val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return fallback
        val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return fallback
        if (h !in 0..23 || m !in 0..59) return fallback
        return "%02d:%02d".format(h, m)
    }

    private fun JSONObject.strOr(key: String, def: String): String =
        if (isNull(key)) def else optString(key, def)

    private fun JSONObject.strOrNull(key: String): String? =
        if (isNull(key)) null else optString(key, "").takeIf { it.isNotEmpty() }
}
