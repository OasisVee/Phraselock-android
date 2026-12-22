package app.phraselock

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.DateFormat
import java.util.Date

// ---- palette -----------------------------------------------------------------------------
internal val C_BG = Color.parseColor("#0D1017")
internal val C_CARD = Color.parseColor("#161B24")
internal val C_STROKE = Color.parseColor("#252C38")
internal val C_STROKE_STRONG = Color.parseColor("#3A4455")
internal val C_FIELD = Color.parseColor("#0F131A")
internal val C_TEXT = Color.parseColor("#EAEEF6")
internal val C_MUTED = Color.parseColor("#8C97A8")
internal val C_ACCENT = Color.parseColor("#7C8CFF")
internal val C_ACCENT_DIM = Color.parseColor("#262D55")
internal val C_GOOD = Color.parseColor("#3DDC97")
internal val C_GOOD_DIM = Color.parseColor("#143324")
internal val C_BAD = Color.parseColor("#FF6B6B")
internal val C_BAD_DIM = Color.parseColor("#3A1E24")

internal const val MP = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

/** Settings screen, built in code (no XML layouts, no extra libraries). */
class MainActivity : Activity() {

    private companion object {
        const val REQ_IMPORT_ADD = 1
        const val REQ_IMPORT_REPLACE = 2
        const val REQ_BACKGROUND = 3
        const val REQ_EXPORT = 4
        const val REQ_BACKUP_SAVE = 5
        const val REQ_BACKUP_RESTORE = 6
        const val REQ_NOTIF = 10
    }

    private enum class Kind { PRIMARY, TONAL, OUTLINE, DANGER, LIGHT }

    private class PermRow(val check: () -> Boolean, val chip: TextView, val btn: TextView)

    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private var suppress = false

    // views refreshed in onResume
    private lateinit var masterSwitch: Switch
    private lateinit var heroStatus: TextView
    private lateinit var statLevel: TextView
    private lateinit var statXp: TextView
    private lateinit var statStreak: TextView
    private lateinit var statDone: TextView
    private lateinit var setupSummary: TextView
    private lateinit var phraseCount: TextView
    private lateinit var phraseSummary: TextView
    private lateinit var pwStatus: TextView
    private lateinit var pauseStatus: TextView
    private var pendingExport: PhraseExport.Format? = null
    private val permRows = ArrayList<PermRow>()
    private val themeSwatches = ArrayList<Pair<View, Int>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        pendingExport = savedInstanceState?.getString("pending_export")?.let {
            runCatching { PhraseExport.Format.valueOf(it) }.getOrNull()
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(32))
        }
        scroll.addView(content, FrameLayout.LayoutParams(MP, WC))
        setContentView(scroll)
        buildUi()
        AppUpdater.check(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExport?.let { outState.putString("pending_export", it.name) }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    // ================================================================== screens

    private fun buildUi() {
        buildHero()
        buildSetupCard()
        buildPhrasesCard()
        buildChallengeCard()
        buildLookCard()
        buildScheduleCard()
        buildSafetyCard()
        buildBackupCard()
        buildDiagnosticsCard()

        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        content.addView(
            tv("PhraseLock v$version · based on PhraseLock by nanana677777 (MIT)", 11f, C_MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(22), 0, 0)
            }
        )
    }

    private fun buildHero() {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#4B57F0"), Color.parseColor("#8A4DF5"))
            ).apply { cornerRadius = dpf(26) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = FrameLayout(this).apply { background = rounded(Color.argb(50, 255, 255, 255), 16) }
        badge.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_lock)
                setColorFilter(Color.WHITE)
            },
            FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        )
        top.addView(badge, lp(dp(48), dp(48)))

        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(tv("PhraseLock", 22f, Color.WHITE, true))
        heroStatus = tv("", 13f, Color.argb(225, 255, 255, 255))
        titles.addView(heroStatus)
        top.addView(titles, lp(0, WC, 1f).apply { marginStart = dp(14); marginEnd = dp(8) })

        masterSwitch = Switch(this)
        tintSwitch(
            masterSwitch,
            thumbOn = Color.WHITE, thumbOff = Color.argb(210, 255, 255, 255),
            trackOn = Color.argb(120, 255, 255, 255), trackOff = Color.argb(50, 255, 255, 255)
        )
        masterSwitch.isChecked = prefs.enabled
        masterSwitch.setOnCheckedChangeListener { _, on -> onMasterToggled(on) }
        top.addView(masterSwitch)
        hero.addView(top)

        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        statLevel = statTile(stats, "Level")
        statXp = statTile(stats, "XP")
        statStreak = statTile(stats, "Streak")
        statDone = statTile(stats, "Done")
        hero.addView(stats, lp(MP, WC).apply { topMargin = dp(18) })

        hero.addView(
            actionBtn("Preview the challenge", Kind.LIGHT) { preview() },
            lp(MP, WC).apply { topMargin = dp(14) }
        )
        content.addView(hero, lp(MP, WC))
    }

    private fun onMasterToggled(on: Boolean) {
        if (suppress) return
        if (on) {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow “Display over other apps” first")
                openOverlaySettings()
            }
            prefs.enabled = true
            UnlockService.send(this)
        } else {
            prefs.enabled = false
            UnlockService.stop(this)
        }
        refreshStatus()
    }

    private fun buildSetupCard() {
        setupSummary = tv("", 12f, C_MUTED)
        val c = card("Setup", "Permissions so unlocks can be caught reliably.", setupSummary)
        permRow(
            c, "Display over other apps", "Required to show the challenge",
            { Settings.canDrawOverlays(this) }, "Allowed", "Allow"
        ) { openOverlaySettings() }
        permRow(
            c, "Notifications", "Shows the Pause button",
            { notificationsAllowed() }, "Allowed", "Allow"
        ) { requestNotifications() }
        permRow(
            c, "Battery optimization", "Stops Android from killing the watcher",
            {
                (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
            }, "Exempt", "Exempt"
        ) { requestBatteryExemption() }
        permRow(
            c, "Device admin", "Harder to stop or uninstall",
            { PhraseLockAdminReceiver.isActive(this) }, "Active", "Enable"
        ) { requestDeviceAdmin() }
    }

    private fun buildPhrasesCard() {
        phraseCount = tv("", 12f, C_MUTED)
        val c = card("Phrases", "Search, filter, edit and organize your list.", phraseCount)
        phraseSummary = tv("", 13f, C_TEXT)
        c.addView(phraseSummary)
        btnRow(
            c,
            actionBtn("Manage phrases", Kind.PRIMARY) {
                startActivity(Intent(this, PhrasesActivity::class.java))
            }
        )
        btnRow(
            c,
            actionBtn("Import & add", Kind.TONAL) { pickFile("*/*", REQ_IMPORT_ADD) },
            actionBtn("Import & replace", Kind.TONAL) { pickFile("*/*", REQ_IMPORT_REPLACE) }
        )
        btnRow(c, actionBtn("Export phrases", Kind.OUTLINE) { exportPhrases() })
        updatePhraseCount()
    }

    private fun buildChallengeCard() {
        val c = card("Challenge", "How hard it is to get past.")
        stepperRow(c, "Rounds", "Phrases to type per unlock", prefs.requiredRepeats, 1, 20) {
            prefs.requiredRepeats = it
        }
        c.addView(tv("Difficulty", 15f).apply { setPadding(0, dp(8), 0, dp(4)) })
        chipGroup(
            c,
            Phrases.DIFFICULTIES.map { d -> d.replaceFirstChar { it.uppercase() } },
            Phrases.DIFFICULTIES.indexOf(prefs.difficulty).coerceAtLeast(0)
        ) { prefs.difficulty = Phrases.DIFFICULTIES[it] }
        toggleRow(c, "Prefer harder phrases", "Weights picks toward higher difficulty", prefs.difficultyWeighting) {
            prefs.difficultyWeighting = it
        }
        divider(c)
        toggleRow(c, "Ignore upper / lower case", null, prefs.caseInsensitive) { prefs.caseInsensitive = it }
        toggleRow(c, "Clear the box after a typo", null, prefs.resetOnError) { prefs.resetOnError = it }
        toggleRow(c, "Keep the correct beginning", "Only clears the part after your first mistake", prefs.keepCorrect) {
            prefs.keepCorrect = it
        }
        toggleRow(c, "Block pasting", null, prefs.disablePaste) { prefs.disablePaste = it }
        toggleRow(c, "Disable backspace", "Can't delete or edit what you've typed", prefs.disableBackspace) {
            prefs.disableBackspace = it
        }
        divider(c)
        stepperRow(c, "Wait before typing", "Seconds of forced delay", prefs.minDelaySeconds, 0, 120, 5, { if (it == 0) "Off" else "${it}s" }) {
            prefs.minDelaySeconds = it
        }
        stepperRow(c, "Lockout per typo", "Seconds locked for each typo in a wrong submit", prefs.lockoutPerMistakeSeconds, 0, 60, 1, { if (it == 0) "Off" else "${it}s" }) {
            prefs.lockoutPerMistakeSeconds = it
        }
        stepperRow(c, "Attempts before lockout", "Wrong submits allowed", prefs.maxAttempts, 0, 20, 1, { if (it == 0) "Off" else "$it" }) {
            prefs.maxAttempts = it
        }
        stepperRow(c, "Lockout length", "Seconds locked out", prefs.lockoutSeconds, 5, 300, 5, { "${it}s" }) {
            prefs.lockoutSeconds = it
        }
    }

    private fun buildLookCard() {
        val c = card("Look", "What the challenge screen looks like.")
        c.addView(tv("Title", 15f).apply { setPadding(0, 0, 0, dp(6)) })
        textField(c, "Type to unlock", prefs.title) { prefs.title = it }
        c.addView(tv("Theme", 15f).apply { setPadding(0, dp(14), 0, dp(8)) })
        themeRow(c)
        divider(c)
        toggleRow(c, "Round counter", null, prefs.showRoundCounter) { prefs.showRoundCounter = it }
        toggleRow(c, "Typing progress bar", null, prefs.showProgress) { prefs.showProgress = it }
        toggleRow(c, "Level / XP / streak line", null, prefs.showStatsLine) { prefs.showStatsLine = it }
        btnRow(
            c,
            actionBtn("Background image", Kind.TONAL) { pickFile("image/*", REQ_BACKGROUND) },
            actionBtn("Remove", Kind.OUTLINE) {
                File(filesDir, "background.img").delete()
                toast("Background removed")
            }
        )
    }

    private fun buildScheduleCard() {
        val c = card("Schedule", "Skip the challenge outside the hours you choose.")
        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (prefs.scheduleEnabled) View.VISIBLE else View.GONE
        }
        toggleRow(c, "Only challenge during set hours", null, prefs.scheduleEnabled) {
            prefs.scheduleEnabled = it
            detail.visibility = if (it) View.VISIBLE else View.GONE
        }
        c.addView(detail, lp(MP, WC))
        dayChips(detail)
        btnRow(
            detail,
            timeButton("From", { prefs.scheduleStart }) { prefs.scheduleStart = it },
            timeButton("Until", { prefs.scheduleEnd }) { prefs.scheduleEnd = it }
        )
    }

    private fun buildSafetyCard() {
        val c = card("Safety", "Your way out if something goes wrong.")
        c.addView(
            tv(
                "Android won't let an app block the notification shade, so the Pause button there always works unless you turn it off below. Set an emergency password and test it before relying on this.",
                12.5f, Color.parseColor("#FFD28A")
            ).apply {
                background = rounded(Color.parseColor("#2B2212"), 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            },
            lp(MP, WC).apply { bottomMargin = dp(8) }
        )
        val pwRow = rowLayout(c)
        pwRow.addView(labels("Emergency password", "Lets you skip the challenge"), lp(0, WC, 1f))
        pwStatus = tv("", 12f, C_MUTED).apply { setPadding(0, 0, dp(10), 0) }
        pwRow.addView(pwStatus)
        pwRow.addView(actionBtn("Change", Kind.TONAL) { passwordFlow() }.apply {
            setPadding(dp(14), dp(8), dp(14), dp(8)); textSize = 13f
        })
        stepperRow(c, "“Are you sure?” screens", "Shown before the password prompt", prefs.emergencyConfirmations, 0, 5) {
            prefs.emergencyConfirmations = it
        }
        toggleRow(c, "Pause button in notification", "Pause for 15 minutes from the shade", prefs.allowPauseFromNotification) {
            prefs.allowPauseFromNotification = it
            if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
        }
        divider(c)
        pauseStatus = tv("", 13f, C_MUTED).apply { setPadding(0, dp(6), 0, dp(2)) }
        c.addView(pauseStatus)
        btnRow(
            c,
            actionBtn("Pause 15 min", Kind.TONAL) { pause(15) },
            actionBtn("Pause 1 hour", Kind.TONAL) { pause(60) },
            actionBtn("Resume", Kind.OUTLINE) {
                prefs.pausedUntil = 0
                if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
                refreshStatus()
            }
        )
    }

    private fun buildBackupCard() {
        val c = card("Backup", "Save or restore all settings, phrases, stats, password, and background.")
        btnRow(
            c,
            actionBtn("Save backup", Kind.TONAL) { saveBackup() },
            actionBtn("Restore backup", Kind.OUTLINE) { pickFile("*/*", REQ_BACKUP_RESTORE) }
        )
    }

    private fun buildDiagnosticsCard() {
        val c = card("Diagnostics", "If unlocks aren't caught: lock, unlock once, then open the log.")
        btnRow(
            c,
            actionBtn("Show event log", Kind.TONAL) { showLog() },
            actionBtn("Clear", Kind.OUTLINE) { Diag.clear(this); toast("Log cleared") }
        )
    }

    // ================================================================== status / actions

    private fun refreshStatus() {
        suppress = true
        masterSwitch.isChecked = prefs.enabled
        suppress = false

        val overlayOk = Settings.canDrawOverlays(this)
        heroStatus.text = when {
            !overlayOk -> "Needs “Display over other apps”"
            !prefs.enabled -> "Off — switch on to challenge every unlock"
            prefs.isPaused() -> "Paused until " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.pausedUntil))
            else -> "Active — watching for unlocks"
        }
        statLevel.text = prefs.level.toString()
        statXp.text = prefs.xp.toString()
        statStreak.text = prefs.firstTryStreak.toString()
        statDone.text = prefs.completions.toString()

        var ready = 0
        for (p in permRows) {
            val ok = p.check()
            if (ok) ready++
            p.chip.visibility = if (ok) View.VISIBLE else View.GONE
            p.btn.visibility = if (ok) View.GONE else View.VISIBLE
        }
        setupSummary.text = "$ready of ${permRows.size} ready"
        setupSummary.setTextColor(if (ready == permRows.size) C_GOOD else C_MUTED)

        updatePhraseCount() // the manager screen may have changed the list

        pwStatus.text = if (prefs.hasEmergencyPassword) "Set" else "Not set"
        pwStatus.setTextColor(if (prefs.hasEmergencyPassword) C_GOOD else C_MUTED)
        pauseStatus.text = if (prefs.isPaused())
            "Paused until " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.pausedUntil))
        else "Not paused"
    }

    private fun updatePhraseCount() {
        val list = prefs.phrases
        phraseCount.text = if (list.size == 1) "1 phrase" else "${list.size} phrases"
        val byDiff = list.groupingBy { it.difficulty }.eachCount()
        val levels = Phrases.DIFFICULTIES.drop(1).mapNotNull { d ->
            byDiff[d]?.let { n -> "${d.replaceFirstChar { c -> c.uppercase() }} $n" }
        }
        val cats = list.map { it.category.lowercase() }.toSet().size
        phraseSummary.text = levels.joinToString(" · ") + if (cats > 1) "\n$cats categories" else ""
    }

    private fun preview() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow “Display over other apps” first")
            openOverlaySettings()
        } else UnlockService.send(this, UnlockService.ACTION_PREVIEW)
    }

    private fun pause(minutes: Int) {
        prefs.pausedUntil = System.currentTimeMillis() + minutes * 60_000L
        if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
        refreshStatus()
    }

    private fun showLog() {
        val text = Diag.read(this)
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val sv = ScrollView(this)
        sv.addView(tv)
        AlertDialog.Builder(this)
            .setTitle("Event log (newest first)")
            .setView(sv)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PhraseLock log", text))
                toast("Copied")
            }
            .show()
    }

    // ================================================================== permissions

    private fun notificationsAllowed() =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            toast("Could not open overlay settings")
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        else toast("Notifications are already allowed on this Android version")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    private fun requestBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                toast("Could not open battery settings")
            }
        }
    }

    private fun requestDeviceAdmin() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, PhraseLockAdminReceiver.component(this@MainActivity))
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.device_admin_description))
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast("Could not open device admin settings")
        }
    }

    // ================================================================== files

    @Suppress("DEPRECATION")
    private fun pickFile(mime: String, req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
        }
        try {
            startActivityForResult(i, req)
        } catch (_: Exception) {
            toast("No file picker available")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_EXPORT) pendingExport = null
            return
        }
        val uri = data?.data ?: run {
            if (requestCode == REQ_EXPORT) pendingExport = null
            return
        }
        when (requestCode) {
            REQ_IMPORT_ADD -> importPhrases(uri, replace = false)
            REQ_IMPORT_REPLACE -> importPhrases(uri, replace = true)
            REQ_BACKGROUND -> setBackground(uri)
            REQ_EXPORT -> exportTo(uri)
            REQ_BACKUP_SAVE -> writeBackup(uri)
            REQ_BACKUP_RESTORE -> restoreBackup(uri)
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx) ?: ""
        }
        return uri.lastPathSegment ?: ""
    }

    private fun importPhrases(uri: Uri, replace: Boolean) {
        try {
            val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            val parsed = Phrases.parseImport(displayName(uri), text)
            if (parsed.isEmpty()) { toast("No phrases found in that file"); return }
            if (replace) {
                val items = Phrases.dedupe(parsed)
                val old = prefs.phrases.size
                AlertDialog.Builder(this)
                    .setTitle("Replace all phrases?")
                    .setMessage("This swaps your $old current phrases for the ${items.size} in that file. It can't be undone.")
                    .setPositiveButton("Replace") { _, _ ->
                        prefs.phrases = items
                        updatePhraseCount()
                        toast("Imported ${items.size} phrases")
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else {
                val current = prefs.phrases
                val fresh = Phrases.mergeNew(current, parsed)
                if (fresh.isEmpty()) { toast("Nothing new — all ${parsed.size} were already in your list"); return }
                prefs.phrases = current + fresh
                updatePhraseCount()
                val skipped = parsed.size - fresh.size
                toast("Added ${fresh.size} phrases" + if (skipped > 0) " ($skipped duplicates skipped)" else "")
            }
        } catch (e: Exception) {
            toast("Could not read that file")
        }
    }

    @Suppress("DEPRECATION")
    private fun exportPhrases() {
        val items = prefs.phrases
        PhraseExport.chooseFormat(this, items.size) { f ->
            pendingExport = f
            try {
                startActivityForResult(PhraseExport.createIntent(f), REQ_EXPORT)
            } catch (_: Exception) {
                pendingExport = null
                toast("No file picker available")
            }
        }
    }

    private fun exportTo(uri: Uri) {
        val f = PhraseExport.resolveFormat(this, uri, pendingExport)
        pendingExport = null
        val items = prefs.phrases
        toast(if (PhraseExport.write(this, uri, f, items)) "Exported ${items.size} phrases" else "Could not write that file")
    }

    private fun setBackground(uri: Uri) {
        val tmp = File(filesDir, "background.tmp")
        val target = File(filesDir, "background.img")
        try {
            val stream = contentResolver.openInputStream(uri) ?: throw IllegalStateException("unreadable")
            stream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                toast("That file is not a valid image")
                return
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
            }
            toast("Background set")
        } catch (_: Exception) {
            toast("Could not read that image")
        } finally {
            tmp.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun saveBackup() {
        try {
            startActivityForResult(SettingsBackup.createExportIntent(), REQ_BACKUP_SAVE)
        } catch (_: Exception) {
            toast("No file picker available")
        }
    }

    private fun writeBackup(uri: Uri) {
        val ok = SettingsBackup.writeToUri(this, uri, prefs)
        toast(if (ok) "Backup saved" else "Could not write backup file")
    }

    private fun restoreBackup(uri: Uri) {
        when (val result = SettingsBackup.readAndParse(this, uri)) {
            is SettingsBackup.ParseResult.Error -> toast(result.message)
            is SettingsBackup.ParseResult.Ok -> {
                val data = result.data
                val phrasesLabel = if (data.phrases.isEmpty()) "existing phrases kept"
                    else "${data.phrases.size} ${if (data.phrases.size == 1) "phrase" else "phrases"}"
                val parts = mutableListOf(
                    phrasesLabel,
                    "all settings",
                    "XP ${data.xp} / ${data.completions} done"
                )
                if (data.hasPassword) parts.add("emergency password")
                if (data.hasBackground) parts.add("background image")
                val note = if (data.enabled && !Settings.canDrawOverlays(this)) {
                    "\n\nNote: Grant “Display over other apps” after restoring to turn PhraseLock back on."
                } else ""
                AlertDialog.Builder(this)
                    .setTitle("Restore backup?")
                    .setMessage("This replaces your current setup with: ${parts.joinToString(", ")}.$note")
                    .setPositiveButton("Restore") { _, _ ->
                        SettingsBackup.apply(this, prefs, data)
                        rebuildUi()
                        toast("Backup restored")
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun rebuildUi() {
        permRows.clear()
        themeSwatches.clear()
        content.removeAllViews()
        buildUi()
        refreshStatus()
    }

    // ================================================================== emergency password

    private fun passwordFlow() {
        if (prefs.hasEmergencyPassword) {
            askText("Current emergency password") { cur ->
                if (prefs.verifyEmergencyPassword(cur)) newPassword() else toast("Wrong password")
            }
        } else newPassword()
    }

    private fun newPassword() = askText("New emergency password (leave empty to remove)") { pw ->
        prefs.setEmergencyPassword(pw)
        toast(if (pw.isEmpty()) "Emergency password removed" else "Emergency password saved")
        refreshStatus()
    }

    private fun askText(title: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 15f
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            background = rounded(C_FIELD, 12, C_STROKE)
            setPadding(dp(12), dp(11), dp(12), dp(11))
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(et, FrameLayout.LayoutParams(MP, WC))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onOk(et.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ================================================================== UI building blocks

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Int) = v * resources.displayMetrics.density
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams =
        if (weight > 0f) LinearLayout.LayoutParams(w, h, weight) else LinearLayout.LayoutParams(w, h)

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null, strokeDp: Int = 1) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpf(radiusDp)
            if (stroke != null) setStroke(dp(strokeDp), stroke)
        }

    private fun ripple(fill: Int, radiusDp: Int, stroke: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(46, 255, 255, 255)),
        rounded(fill, radiusDp, stroke),
        rounded(Color.WHITE, radiusDp)
    )

    private fun tv(text: CharSequence, sp: Float, color: Int = C_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun spacer(h: Int) = View(this).also { it.layoutParams = lp(MP, dp(h)) }

    private fun divider(parent: LinearLayout) {
        parent.addView(
            View(this).apply { setBackgroundColor(C_STROKE) },
            lp(MP, dp(1)).apply { topMargin = dp(6); bottomMargin = dp(6) }
        )
    }

    private fun card(title: String, hint: String? = null, trailing: View? = null): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_CARD, 22, C_STROKE)
            setPadding(dp(18), dp(16), dp(18), dp(14))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv(title.uppercase(), 12f, C_ACCENT, true).apply { letterSpacing = 0.12f }, lp(0, WC, 1f))
        if (trailing != null) head.addView(trailing)
        c.addView(head)
        if (hint != null) c.addView(tv(hint, 13f, C_MUTED).apply { setPadding(0, dp(4), 0, 0) })
        c.addView(spacer(8))
        content.addView(c, lp(MP, WC).apply { topMargin = dp(14) })
        return c
    }

    private fun labels(title: String, sub: String?) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(tv(title, 15f))
        if (sub != null) addView(tv(sub, 12f, C_MUTED).apply { setPadding(0, dp(2), 0, 0) })
    }

    private fun rowLayout(parent: LinearLayout): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        parent.addView(r, lp(MP, WC))
        return r
    }

    private fun tintSwitch(s: Switch, thumbOn: Int, thumbOff: Int, trackOn: Int, trackOff: Int) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        s.thumbTintList = ColorStateList(states, intArrayOf(thumbOn, thumbOff))
        s.trackTintList = ColorStateList(states, intArrayOf(trackOn, trackOff))
    }

    private fun toggleRow(parent: LinearLayout, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        val r = rowLayout(parent)
        r.addView(labels(title, sub), lp(0, WC, 1f).apply { marginEnd = dp(12) })
        val s = Switch(this)
        tintSwitch(s, Color.WHITE, Color.parseColor("#B9C2D0"), C_ACCENT, Color.parseColor("#2C3442"))
        s.isChecked = checked
        s.setOnCheckedChangeListener { _, v -> onChange(v) }
        r.addView(s)
        r.setOnClickListener { s.toggle() }
        return s
    }

    private fun roundBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(C_ACCENT)
        gravity = Gravity.CENTER
        background = ripple(C_ACCENT_DIM, 17)
        isClickable = true
        layoutParams = lp(dp(34), dp(34))
        setOnClickListener { onClick() }
    }

    private fun stepperRow(
        parent: LinearLayout, title: String, sub: String?, initial: Int, min: Int, max: Int,
        step: Int = 1, fmt: (Int) -> String = { it.toString() }, onChange: (Int) -> Unit,
    ) {
        var v = initial.coerceIn(min, max)
        val r = rowLayout(parent)
        r.addView(labels(title, sub), lp(0, WC, 1f).apply { marginEnd = dp(8) })
        val value = tv(fmt(v), 15f, C_TEXT, true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(50)
        }
        fun bump(d: Int) {
            v = (v + d).coerceIn(min, max)
            value.text = fmt(v)
            onChange(v)
        }
        r.addView(roundBtn("−") { bump(-step) })
        r.addView(value)
        r.addView(roundBtn("+") { bump(step) })
    }

    private fun actionBtn(label: String, kind: Kind = Kind.TONAL, onClick: () -> Unit): TextView {
        val (fill, fg, stroke) = when (kind) {
            Kind.PRIMARY -> Triple(C_ACCENT, C_BG, null)
            Kind.TONAL -> Triple(C_ACCENT_DIM, C_ACCENT, null)
            Kind.OUTLINE -> Triple(Color.TRANSPARENT, C_TEXT, C_STROKE_STRONG)
            Kind.DANGER -> Triple(C_BAD_DIM, C_BAD, null)
            Kind.LIGHT -> Triple(Color.WHITE, Color.parseColor("#3A3FC0"), null)
        }
        return TextView(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            background = ripple(fill, 14, stroke)
            setOnClickListener { onClick() }
        }
    }

    private fun btnRow(parent: LinearLayout, vararg buttons: TextView) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.forEachIndexed { i, b ->
            r.addView(b, lp(0, WC, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
        parent.addView(r, lp(MP, WC).apply { topMargin = dp(10) })
    }

    private fun chipGroup(parent: LinearLayout, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = ArrayList<TextView>()
        fun paint(sel: Int) {
            chips.forEachIndexed { i, chip ->
                val on = i == sel
                chip.setTextColor(if (on) C_BG else C_TEXT)
                chip.background = ripple(if (on) C_ACCENT else C_FIELD, 18, if (on) null else C_STROKE)
            }
        }
        options.forEachIndexed { i, label ->
            val chip = TextView(this).apply {
                text = label
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                isClickable = true
                setOnClickListener { paint(i); onSelect(i) }
            }
            chips.add(chip)
            row.addView(chip, lp(WC, WC).apply { marginEnd = dp(8) })
        }
        paint(selected)
        scroll.addView(row)
        parent.addView(scroll, lp(MP, WC).apply { bottomMargin = dp(4) })
    }

    private fun textField(parent: LinearLayout, hint: String, initial: String, onChange: (String) -> Unit) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(initial)
            this.hint = hint
            textSize = 15f
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            background = rounded(C_FIELD, 12, C_STROKE)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
            })
        }
        parent.addView(et, lp(MP, WC))
    }

    private fun themeRow(parent: LinearLayout) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Themes.all.forEachIndexed { i, t ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setOnClickListener { prefs.themeIndex = i; paintSwatches() }
            }
            val dot = View(this)
            col.addView(dot, lp(dp(48), dp(48)))
            col.addView(tv(t.name, 11f, C_MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) })
            themeSwatches.add(dot to i)
            row.addView(col, lp(0, WC, 1f))
        }
        parent.addView(row, lp(MP, WC))
        paintSwatches()
    }

    private fun paintSwatches() {
        for ((v, i) in themeSwatches) {
            val t = Themes.all[i]
            val sel = prefs.themeIndex == i
            v.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(t.bg, t.panel, t.accent)
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(if (sel) 3 else 1), if (sel) C_TEXT else C_STROKE_STRONG)
            }
        }
    }

    private fun dayChips(parent: LinearLayout) {
        val letters = listOf("M", "T", "W", "T", "F", "S", "S")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        letters.forEachIndexed { i, l ->
            val dayChar = i.toString()[0]
            val chip = TextView(this).apply {
                text = l
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isClickable = true
            }
            fun paint() {
                val on = prefs.scheduleDays.contains(dayChar)
                chip.setTextColor(if (on) C_BG else C_TEXT)
                chip.background = ripple(if (on) C_ACCENT else C_FIELD, 20, if (on) null else C_STROKE)
            }
            chip.setOnClickListener {
                val set = prefs.scheduleDays.toSet().toMutableSet()
                if (!set.add(dayChar)) set.remove(dayChar)
                prefs.scheduleDays = set.sorted().joinToString("")
                paint()
            }
            paint()
            row.addView(chip, lp(0, dp(40), 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }
        parent.addView(row, lp(MP, WC).apply { topMargin = dp(6) })
    }

    private fun timeButton(prefix: String, get: () -> String, set: (String) -> Unit): TextView {
        val b = actionBtn("$prefix ${get()}", Kind.TONAL) {}
        b.setOnClickListener {
            val p = get().split(":")
            val h = p.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
            val m = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
            TimePickerDialog(this, { _, hh, mm ->
                val s = "%02d:%02d".format(hh, mm)
                set(s)
                b.text = "$prefix $s"
            }, h, m, true).show()
        }
        return b
    }

    private fun permRow(
        parent: LinearLayout, title: String, sub: String, check: () -> Boolean,
        okLabel: String, actionLabel: String, onAction: () -> Unit,
    ) {
        val r = rowLayout(parent)
        r.addView(labels(title, sub), lp(0, WC, 1f).apply { marginEnd = dp(10) })
        val chip = tv(okLabel, 12f, C_GOOD, true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rounded(C_GOOD_DIM, 14)
        }
        val btn = actionBtn(actionLabel, Kind.PRIMARY, onAction).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            textSize = 13f
        }
        r.addView(chip)
        r.addView(btn)
        permRows.add(PermRow(check, chip, btn))
    }

    private fun statTile(row: LinearLayout, label: String): TextView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            background = rounded(Color.argb(40, 255, 255, 255), 14)
        }
        val v = tv("0", 20f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        col.addView(v, lp(MP, WC))
        col.addView(tv(label, 11f, Color.argb(205, 255, 255, 255)).apply { gravity = Gravity.CENTER }, lp(MP, WC))
        val first = row.childCount == 0
        row.addView(col, lp(0, WC, 1f).apply { if (!first) marginStart = dp(8) })
        return v
    }
}
