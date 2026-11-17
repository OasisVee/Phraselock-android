package app.phraselock

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Settings screen. Built in code (no XML layouts / no extra libraries) to keep the project small. */
class MainActivity : Activity() {

    private companion object {
        const val REQ_IMPORT_ADD = 1
        const val REQ_IMPORT_REPLACE = 2
        const val REQ_BACKGROUND = 3
        const val REQ_NOTIF = 10
    }

    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private lateinit var enabledSwitch: Switch
    private lateinit var overlayStatus: TextView
    private lateinit var notifStatus: TextView
    private lateinit var batteryStatus: TextView
    private lateinit var statsView: TextView
    private lateinit var pauseView: TextView
    private lateinit var phraseEditor: EditText
    private var suppress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(40))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        content.addView(TextView(this).apply {
            text = "PhraseLock"; textSize = 28f; setTypeface(typeface, Typeface.BOLD)
        })
        body("Shows a typing challenge every time you unlock your phone. It is a personal discipline tool, not a security feature.")

        enabledSwitch = switchRow("Show the challenge after every unlock", prefs.enabled) { on ->
            if (suppress) return@switchRow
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

        header("1. Permissions")
        overlayStatus = body("")
        btn("Allow “Display over other apps”") { openOverlaySettings() }
        notifStatus = body("")
        btn("Allow notifications (needed for the Pause button)") { requestNotifications() }
        batteryStatus = body("")
        btn("Exempt from battery optimization") { requestBatteryExemption() }

        header("2. Phrases")
        body("One per line: phrase | category | difficulty (easy, normal, hard, extreme). Category and difficulty are optional.")
        phraseEditor = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            setText(Phrases.toLines(prefs.phrases))
        }
        content.addView(phraseEditor)
        btn("Save phrases") {
            val items = Phrases.parseLines(phraseEditor.text.toString())
            if (items.isEmpty()) toast("Add at least one phrase") else {
                prefs.phrases = items
                toast("Saved ${items.size} phrases")
            }
        }
        btn("Import file and add (TXT / CSV / JSON)") { pickFile("*/*", REQ_IMPORT_ADD) }
        btn("Import file and replace all") { pickFile("*/*", REQ_IMPORT_REPLACE) }

        header("3. Rules")
        numberRow("Rounds to complete", prefs.requiredRepeats) { prefs.requiredRepeats = it.coerceIn(1, 20) }
        spinnerRow("Difficulty", Phrases.DIFFICULTIES, Phrases.DIFFICULTIES.indexOf(prefs.difficulty)) {
            prefs.difficulty = Phrases.DIFFICULTIES[it]
        }
        switchRow("Prefer harder phrases (weighted)", prefs.difficultyWeighting) { prefs.difficultyWeighting = it }
        switchRow("Ignore upper/lower case", prefs.caseInsensitive) { prefs.caseInsensitive = it }
        switchRow("Clear the box after a typo", prefs.resetOnError) { prefs.resetOnError = it }
        switchRow("…but keep the correct beginning", prefs.keepCorrect) { prefs.keepCorrect = it }
        switchRow("Block pasting", prefs.disablePaste) { prefs.disablePaste = it }
        numberRow("Wait before typing (seconds)", prefs.minDelaySeconds) { prefs.minDelaySeconds = it.coerceIn(0, 300) }
        numberRow("Wrong attempts before lockout (0 = never)", prefs.maxAttempts) { prefs.maxAttempts = it.coerceIn(0, 50) }
        numberRow("Lockout length (seconds)", prefs.lockoutSeconds) { prefs.lockoutSeconds = it.coerceIn(1, 600) }

        header("4. Look")
        textRow("Title", prefs.title) { prefs.title = it }
        spinnerRow("Theme", Themes.all.map { it.name }, prefs.themeIndex) { prefs.themeIndex = it }
        switchRow("Show round counter", prefs.showRoundCounter) { prefs.showRoundCounter = it }
        switchRow("Show typing progress bar", prefs.showProgress) { prefs.showProgress = it }
        switchRow("Show level / XP / streak line", prefs.showStatsLine) { prefs.showStatsLine = it }
        btn("Choose background image") { pickFile("image/*", REQ_BACKGROUND) }
        btn("Remove background image") {
            File(filesDir, "background.img").delete()
            toast("Background removed")
        }

        header("5. Schedule")
        switchRow("Only challenge during these times", prefs.scheduleEnabled) { prefs.scheduleEnabled = it }
        val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        days.forEachIndexed { idx, name ->
            dayRow.addView(CheckBox(this).apply {
                text = name
                textSize = 11f
                isChecked = prefs.scheduleDays.contains(idx.toString())
                setOnCheckedChangeListener { _, _ ->
                    val sb = StringBuilder()
                    for (i in 0 until dayRow.childCount) {
                        if ((dayRow.getChildAt(i) as CheckBox).isChecked) sb.append(i)
                    }
                    prefs.scheduleDays = sb.toString()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        content.addView(dayRow)
        textRow("From (HH:mm)", prefs.scheduleStart) { prefs.scheduleStart = it }
        textRow("Until (HH:mm)", prefs.scheduleEnd) { prefs.scheduleEnd = it }

        header("6. Safety")
        body("Set an emergency password and test it before relying on this. Android can't stop you pulling down the notification shade, so the Pause button there is the ultimate escape hatch unless you turn it off.")
        btn("Set / change emergency password") { passwordFlow() }
        numberRow("“Are you sure?” screens before the password", prefs.emergencyConfirmations) {
            prefs.emergencyConfirmations = it.coerceIn(0, 5)
        }
        switchRow("Allow “Pause 15 min” in the notification", prefs.allowPauseFromNotification) {
            prefs.allowPauseFromNotification = it
            if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
        }
        pauseView = body("")
        btn("Pause for 15 minutes") { pause(15) }
        btn("Pause for 1 hour") { pause(60) }
        btn("Resume now") {
            prefs.pausedUntil = 0
            if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
            refreshStatus()
        }

        header("7. Try it")
        btn("Preview the challenge now") {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow “Display over other apps” first"); openOverlaySettings()
            } else UnlockService.send(this, UnlockService.ACTION_PREVIEW)
        }
        statsView = body("")

        header("8. Diagnostics")
        body("If unlocks aren't caught: lock the phone, unlock it once, then open the log and send it to me.")
        btn("Show event log") { showLog() }
        btn("Clear event log") { Diag.clear(this); toast("Log cleared") }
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
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("PhraseLock log", text))
                toast("Copied")
            }
            .show()
    }

    // ------------------------------------------------------------------ status

    private fun refreshStatus() {
        suppress = true
        enabledSwitch.isChecked = prefs.enabled
        suppress = false
        overlayStatus.text = "Display over other apps: " + if (Settings.canDrawOverlays(this)) "allowed ✓" else "NOT allowed ✗"
        notifStatus.text = "Notifications: " + if (notificationsAllowed()) "allowed ✓" else "not allowed"
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        batteryStatus.text = "Battery optimization exemption: " + if (pm.isIgnoringBatteryOptimizations(packageName)) "granted ✓" else "not granted"
        pauseView.text = if (prefs.isPaused())
            "Paused until " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(prefs.pausedUntil))
        else "Not paused"
        statsView.text = "Level ${prefs.level} · XP ${prefs.xp} · First-try streak ${prefs.firstTryStreak} · Completed ${prefs.completions}"
    }

    private fun notificationsAllowed() =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun pause(minutes: Int) {
        prefs.pausedUntil = System.currentTimeMillis() + minutes * 60_000L
        if (prefs.enabled) UnlockService.send(this, UnlockService.ACTION_REFRESH)
        refreshStatus()
    }

    // ------------------------------------------------------------------ permissions

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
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
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // ------------------------------------------------------------------ files

    private fun pickFile(mime: String, req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
        }
        startActivityForResult(i, req)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_IMPORT_ADD -> importPhrases(uri, replace = false)
            REQ_IMPORT_REPLACE -> importPhrases(uri, replace = true)
            REQ_BACKGROUND -> setBackground(uri)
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
            val items = Phrases.parseImport(displayName(uri), text)
            if (items.isEmpty()) { toast("No phrases found in that file"); return }
            prefs.phrases = if (replace) items else prefs.phrases + items
            phraseEditor.setText(Phrases.toLines(prefs.phrases))
            toast("Imported ${items.size} phrases")
        } catch (e: Exception) {
            toast("Could not read that file")
        }
    }

    private fun setBackground(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)!!.use { input ->
                File(filesDir, "background.img").outputStream().use { out -> input.copyTo(out) }
            }
            toast("Background set")
        } catch (e: Exception) {
            toast("Could not read that image")
        }
    }

    // ------------------------------------------------------------------ emergency password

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
    }

    private fun askText(title: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(et)
            .setPositiveButton("OK") { _, _ -> onOk(et.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ view helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun header(t: String) {
        content.addView(TextView(this).apply {
            text = t; textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(24), 0, dp(6))
        })
    }

    private fun body(t: String): TextView {
        val v = TextView(this).apply { text = t; textSize = 14f; alpha = 0.85f; setPadding(0, dp(4), 0, dp(4)) }
        content.addView(v)
        return v
    }

    private fun btn(label: String, onClick: () -> Unit): Button {
        val b = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { onClick() } }
        content.addView(b)
        return b
    }

    private fun switchRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): Switch {
        val s = Switch(this).apply {
            text = label; isChecked = initial
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        content.addView(s)
        return s
    }

    private fun watcher(f: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { f(s?.toString() ?: "") }
    }

    private fun numberRow(label: String, initial: Int, onChange: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { text = label }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial.toString())
            minEms = 3
            gravity = Gravity.END
            addTextChangedListener(watcher { onChange(it.toIntOrNull() ?: 0) })
        })
        content.addView(row)
    }

    private fun textRow(label: String, initial: String, onChange: (String) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { text = label }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(initial)
            minEms = 8
            addTextChangedListener(watcher { onChange(it) })
        })
        content.addView(row)
    }

    private fun spinnerRow(label: String, options: List<String>, selected: Int, onChange: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { text = label }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        sp.setSelection(selected.coerceIn(0, options.lastIndex))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { onChange(pos) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        row.addView(sp)
        content.addView(row)
    }
}
