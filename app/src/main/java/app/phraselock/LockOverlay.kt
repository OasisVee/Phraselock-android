package app.phraselock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import java.io.File
import java.text.Normalizer

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Swallows BACK so the overlay can't be dismissed with the back gesture. */
private class GuardFrame(
    c: Context,
    var onFocusRegained: (() -> Unit)? = null,
) : FrameLayout(c) {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) onFocusRegained?.invoke()
    }
}

/** EditText that can refuse paste and/or block backspace, deletions, cut, and moving the cursor back. */
private class GuardedEditText(
    c: Context,
    var blockPaste: Boolean,
    var blockBackspace: Boolean = false,
) : EditText(c) {

    var allowProgrammaticEdit = false

    init {
        if (blockBackspace) {
            filters = arrayOf(InputFilter { source, start, end, dest, dstart, dend ->
                if (!blockBackspace || allowProgrammaticEdit) return@InputFilter null
                val deletedLen = dend - dstart
                if (deletedLen > 0) {
                    val oldSlice = dest.subSequence(dstart, dend).toString()
                    val newSlice = source.subSequence(start, end).toString()
                    if (!newSlice.startsWith(oldSlice)) {
                        return@InputFilter dest.subSequence(dstart, dend)
                    }
                }
                null
            })
        }
    }

    fun setProgrammaticText(value: CharSequence) {
        allowProgrammaticEdit = true
        try {
            setText(value)
            setSelection(text?.length ?: 0)
        } finally {
            allowProgrammaticEdit = false
        }
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (blockPaste && (id == android.R.id.paste || id == android.R.id.pasteAsPlainText)) return true
        if (blockBackspace && id == android.R.id.cut) return true
        return super.onTextContextMenuItem(id)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (blockBackspace && (event.keyCode == KeyEvent.KEYCODE_DEL || event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        if (!blockBackspace) return base
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean = true
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean = true
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_DEL || event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (blockBackspace && !allowProgrammaticEdit) {
            val len = text?.length ?: 0
            if (selStart != len || selEnd != len) {
                post {
                    if (blockBackspace && !allowProgrammaticEdit) {
                        val curLen = text?.length ?: 0
                        if (selectionStart != curLen || selectionEnd != curLen) {
                            setSelection(curLen)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The full-screen typing challenge, drawn as a TYPE_APPLICATION_OVERLAY window owned by
 * UnlockService. Being an overlay (not an Activity) means it can appear straight after an
 * unlock without Android's background-activity-start restrictions, and it stays on top if
 * the user presses Home or opens Recents.
 */
class LockOverlay(
    private val base: Context,
    private val prefs: Prefs,
    private val preview: Boolean,
    private val onFinished: () -> Unit,
) {
    private val ctx: Context = ContextThemeWrapper(base, R.style.Theme_PhraseLock)
    private val wm = base.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val imm = base.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val handler = Handler(Looper.getMainLooper())
    private val th = Themes.all[prefs.themeIndex.coerceIn(0, Themes.all.lastIndex)]
    private val items = Phrases.active(prefs)

    private var root: FrameLayout? = null
    private lateinit var challengePanel: LinearLayout
    private lateinit var emergencyPanel: LinearLayout
    private lateinit var roundView: TextView
    private lateinit var phraseView: TextView
    private lateinit var statusView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var input: GuardedEditText
    private lateinit var submitBtn: Button

    private var current = Phrases.DEFAULTS[0]
    private var previousPhrase: String? = prefs.lastPhrase.ifEmpty { null }
    private var round = 0
    private var sessionErrors = 0
    private var attempts = 0
    private var lastLen = 0
    private var emStep = 0
    private var done = false
    private var tick: Runnable? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ lifecycle

    fun show() {
        try {
            val view = buildUi()
            root = view
            newRound()
            wm.addView(view, params())
            applyImmersive(view)
            view.post { applyImmersive(view) }
            if (prefs.minDelaySeconds > 0) {
                countdown(prefs.minDelaySeconds, th.accent, { "Please wait… ${it}s" }) {}
            } else {
                refocus()
            }
        } catch (e: Exception) {
            Log.e("PhraseLock", "Could not show overlay", e)
            Diag.log(base, "overlay FAILED: ${e.javaClass.simpleName}: ${e.message}")
            root = null
            if (!done) { done = true; onFinished() }
        }
    }

    /** Removes the window without recording anything. Safe to call twice. */
    fun hide() {
        tick?.let { handler.removeCallbacks(it) }
        handler.removeCallbacksAndMessages(null)
        val r = root ?: return
        root = null
        try { imm.hideSoftInputFromWindow(r.windowToken, 0) } catch (_: Exception) {}
        try { wm.removeView(r) } catch (_: Exception) {}
    }

    fun refocus() {
        val r = root ?: return
        applyImmersive(r)
        if (!::input.isInitialized || emergencyPanel.visibility == View.VISIBLE) return
        input.requestFocus()
        handler.postDelayed({ imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }, 300)
    }

    private fun applyImmersive(view: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            view.windowInsetsController?.let { c ->
                c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            view.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    private fun finishChallenge(completed: Boolean) {
        if (done) return
        done = true
        Diag.log(base, if (completed) "challenge completed" else "challenge closed without completing")
        if (completed && !preview) {
            prefs.completions += 1
            prefs.firstTryStreak = if (sessionErrors == 0) prefs.firstTryStreak + 1 else 0
        }
        hide()
        onFinished()
    }

    @Suppress("DEPRECATION")
    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
        PixelFormat.OPAQUE
    ).apply {
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
        }
        title = "PhraseLock"
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi(): FrameLayout {
        val frame = GuardFrame(ctx)
        frame.onFocusRegained = { applyImmersive(frame) }
        frame.setBackgroundColor(th.bg)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 30) {
            frame.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }

        loadBackground()?.let { bmp ->
            val iv = ImageView(ctx)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.setImageBitmap(bmp)
            frame.addView(iv, FrameLayout.LayoutParams(MATCH, MATCH))
            val dim = View(ctx)
            dim.setBackgroundColor(Color.argb(150, 0, 0, 0))
            frame.addView(dim, FrameLayout.LayoutParams(MATCH, MATCH))
        }

        val scroll = ScrollView(ctx)
        scroll.isFillViewport = true
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        val pad = dp(18)
        col.setPadding(pad, pad, pad, pad)
        frame.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                col.setPadding(pad + cutout.left, pad + cutout.top, pad + cutout.right, pad + maxOf(cutout.bottom, ime.bottom))
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                val topCutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout?.safeInsetTop ?: 0 else 0
                @Suppress("DEPRECATION")
                val bottomInset = insets.systemWindowInsetBottom
                col.setPadding(pad, pad + topCutout, pad, pad + bottomInset)
                insets
            }
        }
        scroll.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        frame.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

        challengePanel = panel()
        emergencyPanel = panel()
        emergencyPanel.visibility = View.GONE
        col.addView(challengePanel, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(emergencyPanel, LinearLayout.LayoutParams(MATCH, WRAP))

        // --- challenge panel ---
        challengePanel.addView(label(prefs.title.ifBlank { "Type to unlock" }, 22f, th.accent, bold = true))

        roundView = label("", 13f, th.text)
        roundView.alpha = 0.75f
        if (prefs.showRoundCounter) challengePanel.addView(roundView)

        phraseView = label("", 20f, th.text, bold = true)
        phraseView.setPadding(0, dp(18), 0, dp(14))
        challengePanel.addView(phraseView)

        progressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
        progressBar.progressTintList = android.content.res.ColorStateList.valueOf(th.accent)
        if (prefs.showProgress) challengePanel.addView(progressBar, LinearLayout.LayoutParams(MATCH, dp(8)))

        input = GuardedEditText(ctx, prefs.disablePaste, prefs.disableBackspace)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        input.setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        input.setTextColor(th.text)
        input.setHintTextColor(ColorUtils.setAlphaComponent(th.text, 110))
        input.hint = "Type the phrase here"
        input.textSize = 18f
        input.maxLines = 5
        input.setOnEditorActionListener { _, actionId, event ->
            val isDone = actionId == EditorInfo.IME_ACTION_DONE && (event == null || event.action == KeyEvent.ACTION_DOWN)
            val isEnterDown = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (isDone || isEnterDown) {
                submit(); true
            } else event?.keyCode == KeyEvent.KEYCODE_ENTER
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val e = s ?: return
                if (input.allowProgrammaticEdit) {
                    lastLen = e.length
                    updateProgress()
                    return
                }
                // Heuristic paste guard: gesture typing adds one word at a time, a paste adds a lot.
                if (prefs.disablePaste && e.length - lastLen > 30) {
                    lastLen = 0
                    input.setProgrammaticText("")
                    setStatus("Pasting is disabled.", th.error)
                    return
                }
                lastLen = e.length
                updateProgress()
            }
        })
        challengePanel.addView(input, LinearLayout.LayoutParams(MATCH, WRAP))

        statusView = label("", 14f, th.error)
        statusView.setPadding(0, dp(8), 0, dp(4))
        challengePanel.addView(statusView)

        submitBtn = button("Submit", primary = true) { submit() }
        challengePanel.addView(submitBtn)

        if (prefs.showStatsLine) {
            val stats = label("Level ${prefs.level} · XP ${prefs.xp} · First-try streak ${prefs.firstTryStreak}", 12f, th.text)
            stats.alpha = 0.6f
            stats.setPadding(0, dp(12), 0, 0)
            challengePanel.addView(stats)
        }

        if (preview) {
            challengePanel.addView(button("Close preview", primary = false) { finishChallenge(false) })
        } else if (prefs.hasEmergencyPassword) {
            challengePanel.addView(button("Emergency unlock", primary = false) {
                emStep = 0
                challengePanel.visibility = View.GONE
                emergencyPanel.visibility = View.VISIBLE
                renderEmergency()
            })
        }
        return frame
    }

    private fun panel(): LinearLayout {
        val p = LinearLayout(ctx)
        p.orientation = LinearLayout.VERTICAL
        p.setPadding(dp(20), dp(20), dp(20), dp(20))
        p.background = GradientDrawable().apply {
            setColor(th.panel)
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), ColorUtils.setAlphaComponent(th.accent, 140))
        }
        return p
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val v = TextView(ctx)
        v.text = t
        v.textSize = size
        v.setTextColor(color)
        if (bold) v.setTypeface(v.typeface, Typeface.BOLD)
        return v
    }

    private fun button(t: String, primary: Boolean, onClick: () -> Unit): Button {
        val b = Button(ctx)
        b.text = t
        b.isAllCaps = false
        val fill = if (primary) th.accent else Color.TRANSPARENT
        b.setTextColor(if (primary) readableOn(th.accent) else th.text)
        b.background = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(12).toFloat()
            if (!primary) setStroke(dp(1), ColorUtils.setAlphaComponent(th.text, 90))
        }
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = dp(10)
        b.layoutParams = lp
        return b
    }

    private fun readableOn(bg: Int) =
        if (ColorUtils.calculateLuminance(bg) > 0.5) Color.BLACK else Color.WHITE

    private fun loadBackground(): Bitmap? {
        val f = File(base.applicationContext.filesDir, "background.img")
        if (!f.exists()) return null
        return try {
            val dm = ctx.resources.displayMetrics
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    if (w > 0 && h > 0 && dm.widthPixels > 0 && dm.heightPixels > 0) {
                        var s = 1
                        while (w / (s * 2) >= dm.widthPixels && h / (s * 2) >= dm.heightPixels) s *= 2
                        if (s > 1) decoder.setTargetSampleSize(s)
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                var s = 1
                if (bounds.outWidth > 0 && bounds.outHeight > 0 && dm.widthPixels > 0 && dm.heightPixels > 0) {
                    while (bounds.outWidth / (s * 2) >= dm.widthPixels && bounds.outHeight / (s * 2) >= dm.heightPixels) s *= 2
                }
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            }
        } catch (t: Throwable) {
            null
        }
    }

    // ------------------------------------------------------------------ challenge logic

    private fun newRound() {
        current = Phrases.pickNext(prefs, items, previousPhrase, prefs.difficultyWeighting)
        previousPhrase = current.text
        if (!preview) prefs.lastPhrase = current.text
        phraseView.text = current.text
        roundView.text = "Round ${round + 1} of ${prefs.requiredRepeats.coerceAtLeast(1)}"
        progressBar.max = current.text.length
        lastLen = 0
        input.setProgrammaticText("")
        updateProgress()
    }

    private fun ch(c: Char): Char {
        var x = when (c) {
            '\u2018', '\u2019' -> '\''
            '\u201C', '\u201D' -> '"'
            '\u2013', '\u2014' -> '-'
            else -> c
        }
        if (prefs.caseInsensitive) x = x.lowercaseChar()
        return x
    }

    private fun norm(s: String): String {
        var t = Normalizer.normalize(s, Normalizer.Form.NFC).trim()
        t = t.replace("\u2026", "...").replace(Regex("\\s+"), " ")
        return t.map { ch(it) }.joinToString("")
    }

    private fun correctPrefixBounds(typed: String, target: String): Pair<Int, Int> {
        var ti = 0
        var gi = 0
        while (ti < typed.length && typed[ti].isWhitespace()) ti++
        while (gi < target.length && target[gi].isWhitespace()) gi++
        val startGi = gi
        while (ti < typed.length && gi < target.length) {
            if (typed[ti].isWhitespace() && target[gi].isWhitespace()) {
                while (ti < typed.length && typed[ti].isWhitespace()) ti++
                while (gi < target.length && target[gi].isWhitespace()) gi++
                continue
            }
            if (typed[ti] == '\u2026' && target.startsWith("...", gi)) {
                ti += 1; gi += 3; continue
            }
            if (target[gi] == '\u2026' && typed.startsWith("...", ti)) {
                ti += 3; gi += 1; continue
            }
            if (ch(typed[ti]) == ch(target[gi])) {
                ti++; gi++
            } else break
        }
        val matched = gi - startGi
        return (if (matched > 0) ti else 0) to matched
    }

    private fun updateProgress() {
        if (!prefs.showProgress) return
        progressBar.progress = correctPrefixBounds(input.text.toString(), current.text).second
    }

    private fun setStatus(msg: String, color: Int) {
        statusView.setTextColor(color)
        statusView.text = msg
    }

    private fun setBusy(busy: Boolean) {
        input.isEnabled = !busy
        submitBtn.isEnabled = !busy
        submitBtn.alpha = if (busy) 0.5f else 1f
        if (!busy) refocus()
    }

    private fun countdown(seconds: Int, color: Int, message: (Int) -> String, onEnd: () -> Unit) {
        tick?.let { handler.removeCallbacks(it) }
        setBusy(true)
        var left = seconds
        val r = object : Runnable {
            override fun run() {
                if (left <= 0) {
                    setBusy(false)
                    statusView.text = ""
                    onEnd()
                    return
                }
                setStatus(message(left), color)
                left--
                handler.postDelayed(this, 1000)
            }
        }
        tick = r
        r.run()
    }

    private val errorLines = listOf(
        "Not quite — try again.",
        "That doesn't match. Look closely.",
        "Typo detected. Try again.",
        "Almost. Check every character.",
    )

    private fun submit() {
        if (done || !input.isEnabled) return
        val typedRaw = input.text.toString()
        if (norm(typedRaw) == norm(current.text)) onCorrect() else onWrong(typedRaw)
    }

    private fun onCorrect() {
        if (!preview) prefs.xp += 10 * Phrases.weight(current.difficulty)
        round++
        if (round >= prefs.requiredRepeats.coerceAtLeast(1)) {
            finishChallenge(true)
        } else {
            setStatus("Correct.", th.accent)
            newRound()
        }
    }

    private fun onWrong(typedRaw: String) {
        sessionErrors++
        attempts++
        setStatus(errorLines.random(), th.error)
        if (prefs.resetOnError) {
            if (prefs.keepCorrect) {
                val n = correctPrefixBounds(typedRaw, current.text).first
                input.setProgrammaticText(typedRaw.substring(0, n))
            } else {
                input.setProgrammaticText("")
            }
        }
        val typos = editDistance(norm(typedRaw), norm(current.text)).coerceAtLeast(1)
        val perTypo = prefs.lockoutPerMistakeSeconds
        val perTypoLock = if (perTypo > 0) perTypo * typos else 0
        val max = prefs.maxAttempts
        val attemptLock = if (max > 0 && attempts >= max) {
            attempts = 0
            prefs.lockoutSeconds.coerceAtLeast(1)
        } else 0
        val lockSeconds = maxOf(perTypoLock, attemptLock)
        if (lockSeconds > 0) {
            val isPerTypo = perTypoLock >= attemptLock
            val typoLabel = if (typos == 1) "1 typo" else "$typos typos"
            countdown(lockSeconds, th.error, {
                if (isPerTypo) "$typoLabel — locked out for ${it}s"
                else "Locked out — try again in ${it}s"
            }) {}
        }
    }

    /** Levenshtein edit distance: counts substitutions, insertions, and deletions as typos. */
    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                val sub = prev[j - 1] + cost
                val del = prev[j] + 1
                val ins = curr[j - 1] + 1
                curr[j] = minOf(sub, minOf(del, ins))
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    // ------------------------------------------------------------------ emergency unlock

    private fun closeEmergency() {
        emergencyPanel.visibility = View.GONE
        challengePanel.visibility = View.VISIBLE
        refocus()
    }

    private fun renderEmergency() {
        emergencyPanel.removeAllViews()
        val total = prefs.emergencyConfirmations.coerceIn(0, 5)
        if (emStep < total) {
            emergencyPanel.addView(label("Are you sure you want to skip the challenge? (${emStep + 1}/$total)", 18f, th.text))
            emergencyPanel.addView(button("Continue anyway", primary = false) { emStep++; renderEmergency() })
            emergencyPanel.addView(button("Back to the challenge", primary = true) { closeEmergency() })
            return
        }
        emergencyPanel.addView(label("Enter your emergency password.", 18f, th.text))
        val pw = GuardedEditText(ctx, false)
        pw.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        pw.setTextColor(th.text)
        pw.imeOptions = EditorInfo.IME_ACTION_DONE
        val msg = label("", 14f, th.error)
        val unlock = {
            if (prefs.verifyEmergencyPassword(pw.text.toString())) {
                if (!preview) prefs.resetStats()
                finishChallenge(false)
            } else {
                msg.text = "Wrong password."
                pw.setText("")
            }
        }
        pw.setOnEditorActionListener { _, actionId, event ->
            val isDone = actionId == EditorInfo.IME_ACTION_DONE && (event == null || event.action == KeyEvent.ACTION_DOWN)
            val isEnterDown = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (isDone || isEnterDown) {
                unlock(); true
            } else event?.keyCode == KeyEvent.KEYCODE_ENTER
        }
        emergencyPanel.addView(pw, LinearLayout.LayoutParams(MATCH, WRAP))
        emergencyPanel.addView(msg)
        emergencyPanel.addView(button("Unlock", primary = true) { unlock() })
        emergencyPanel.addView(button("Back", primary = false) { closeEmergency() })
        pw.requestFocus()
        handler.postDelayed({ imm.showSoftInput(pw, InputMethodManager.SHOW_IMPLICIT) }, 300)
    }
}
