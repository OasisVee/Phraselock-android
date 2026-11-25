package app.phraselock

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Phrase manager: a searchable, filterable, virtualized list for big phrase collections.
 * Built in code like the rest of the app (no XML layouts, no extra libraries).
 */
class PhrasesActivity : Activity() {

    private enum class Sort(val label: String) {
        NEWEST("Newest first"), OLDEST("Oldest first"), AZ("A–Z")
    }

    private class Row(val root: LinearLayout, val text: TextView, val cat: TextView, val diff: TextView)

    private companion object {
        const val REQ_EXPORT = 1
    }

    private var pendingExport: PhraseExport.Format? = null

    private lateinit var prefs: Prefs

    /** The full list, in storage order. */
    private val all = ArrayList<PhraseItem>()

    /** Indices into [all] that pass the current search/filters, in display order. */
    private var shown: List<Int> = emptyList()

    private var query = ""
    private var diffFilter = "all"
    private var catFilter: String? = null // lowercase category key, null = every category
    private var sort = Sort.NEWEST
    private val catNames = HashMap<String, String>() // lowercase key -> display name

    private lateinit var search: EditText
    private lateinit var countView: TextView
    private lateinit var sortView: TextView
    private lateinit var emptyView: TextView
    private lateinit var list: ListView
    private lateinit var diffRow: LinearLayout
    private lateinit var catScroll: HorizontalScrollView
    private lateinit var catRow: LinearLayout
    private val diffChips = ArrayList<Pair<String, TextView>>()
    private val catChips = ArrayList<Pair<String?, TextView>>()

    private val adapter = PhraseAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val applyFilter = Runnable { refilter() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        pendingExport = savedInstanceState?.getString("pending_export")?.let {
            runCatching { PhraseExport.Format.valueOf(it) }.getOrNull()
        }
        all.addAll(prefs.phrases)
        buildUi()
        rebuildCategories()
        refilter()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExport?.let { outState.putString("pending_export", it.name) }
    }

    override fun onDestroy() {
        handler.removeCallbacks(applyFilter)
        super.onDestroy()
    }

    // ================================================================== UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), 0)
        }

        // header: back, title, add, menu
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(roundBtn("‹") { finish() })
        head.addView(
            tv("Phrases", 22f, C_TEXT, true),
            lp(0, WC, 1f).apply { marginStart = dp(12) }
        )
        head.addView(
            pillBtn("+ Add") { showEditor(-1) },
            lp(WC, WC).apply { marginEnd = dp(8) }
        )
        head.addView(roundBtn("⋯") { showMenu(it) })
        root.addView(head, lp(MP, WC))

        // search
        search = EditText(this).apply {
            hint = "Search phrases or categories"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            textSize = 15f
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            background = rounded(C_FIELD, 12, C_STROKE)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString() ?: ""
                    handler.removeCallbacks(applyFilter)
                    handler.postDelayed(applyFilter, 150)
                }
            })
            setOnEditorActionListener { v, _, _ -> hideKeyboard(v); true }
        }
        root.addView(search, lp(MP, WC).apply { topMargin = dp(14) })

        // difficulty chips
        val diffScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        diffRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diffScroll.addView(diffRow)
        Phrases.DIFFICULTIES.forEach { d ->
            val label = if (d == "all") "All levels" else d.replaceFirstChar { it.uppercase() }
            val chip = chip(label) {
                diffFilter = d
                repaintChips()
                refilter()
            }
            diffChips.add(d to chip)
            diffRow.addView(chip, lp(WC, WC).apply { marginEnd = dp(8) })
        }
        root.addView(diffScroll, lp(MP, WC).apply { topMargin = dp(10) })

        // category chips (rebuilt whenever the data changes)
        catScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(catRow)
        root.addView(catScroll, lp(MP, WC).apply { topMargin = dp(8) })

        // count + sort
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        countView = tv("", 12f, C_MUTED)
        meta.addView(countView, lp(0, WC, 1f))
        sortView = tv("", 12f, C_ACCENT, true).apply {
            setPadding(dp(8), dp(8), 0, dp(8))
            isClickable = true
            setOnClickListener {
                sort = Sort.values()[(sort.ordinal + 1) % Sort.values().size]
                refilter()
            }
        }
        meta.addView(sortView)
        root.addView(meta, lp(MP, WC).apply { topMargin = dp(4) })

        // list + empty state
        val frame = FrameLayout(this)
        list = ListView(this).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(8)
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = true
            isFastScrollEnabled = true
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(24))
            adapter = this@PhrasesActivity.adapter
            setOnItemClickListener { _, _, pos, _ ->
                if (pos !in shown.indices) return@setOnItemClickListener
                hideKeyboard(search)
                showEditor(shown[pos])
            }
        }
        frame.addView(list, FrameLayout.LayoutParams(MP, MP))
        emptyView = tv("No phrases match.\nTap to clear the search and filters.", 14f, C_MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { clearFilters() }
        }
        frame.addView(emptyView, FrameLayout.LayoutParams(MP, WC, Gravity.CENTER))
        root.addView(frame, lp(MP, 0, 1f))

        setContentView(root)
    }

    private fun rebuildCategories() {
        val counts = LinkedHashMap<String, Int>()
        catNames.clear()
        for (p in all) {
            val k = p.category.lowercase()
            counts[k] = (counts[k] ?: 0) + 1
            catNames.getOrPut(k) { p.category }
        }
        if (catFilter != null && !counts.containsKey(catFilter!!)) catFilter = null

        catRow.removeAllViews()
        catChips.clear()
        catScroll.visibility = if (counts.size > 1) View.VISIBLE else View.GONE

        val allChip = chip("All categories") { catFilter = null; repaintChips(); refilter() }
        catChips.add(null to allChip)
        catRow.addView(allChip, lp(WC, WC).apply { marginEnd = dp(8) })

        counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .forEach { e ->
                val key = e.key
                val chip = chip("${catNames[key]} · ${e.value}") {
                    catFilter = if (catFilter == key) null else key
                    repaintChips()
                    refilter()
                }
                catChips.add(key to chip)
                catRow.addView(chip, lp(WC, WC).apply { marginEnd = dp(8) })
            }
        repaintChips()
    }

    private fun repaintChips() {
        diffChips.forEach { (d, c) -> styleChip(c, d == diffFilter) }
        catChips.forEach { (k, c) -> styleChip(c, k == catFilter) }
    }

    // ================================================================== filtering

    private fun refilter(resetScroll: Boolean = true) {
        handler.removeCallbacks(applyFilter)
        val q = query.trim()
        val idx = ArrayList<Int>(all.size)
        for (i in all.indices) {
            val p = all[i]
            if (diffFilter != "all" && p.difficulty != diffFilter) continue
            if (catFilter != null && p.category.lowercase() != catFilter) continue
            if (q.isNotEmpty() &&
                !p.text.contains(q, ignoreCase = true) &&
                !p.category.contains(q, ignoreCase = true)
            ) continue
            idx.add(i)
        }
        when (sort) {
            Sort.NEWEST -> idx.reverse()
            Sort.OLDEST -> Unit
            Sort.AZ -> idx.sortWith(Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(all[a].text, all[b].text) })
        }
        shown = idx
        adapter.notifyDataSetChanged()
        if (resetScroll) list.setSelection(0)

        val noun = if (all.size == 1) "phrase" else "phrases"
        countView.text = if (idx.size == all.size) "${all.size} $noun" else "${idx.size} of ${all.size} $noun"
        sortView.text = "Sort: ${sort.label}"
        emptyView.visibility = if (idx.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun clearFilters() {
        query = ""
        diffFilter = "all"
        catFilter = null
        search.setText("") // triggers a debounced refilter; do it now too
        repaintChips()
        refilter()
    }

    // ================================================================== list rows

    private inner class PhraseAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): PhraseItem = all[shown[position]]
        override fun getItemId(position: Int) = shown[position].toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView?.tag as? Row) ?: newRow().also { it.root.tag = it }
            val p = all[shown[position]]
            row.text.text = p.text
            row.cat.text = p.category
            row.diff.text = p.difficulty.replaceFirstChar { it.uppercase() }
            val col = diffColor(p.difficulty)
            row.diff.setTextColor(col)
            row.diff.background = rounded(Color.argb(40, Color.red(col), Color.green(col), Color.blue(col)), 10)
            return row.root
        }
    }

    private fun newRow(): Row {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(C_CARD, 16, C_STROKE)
            layoutParams = android.widget.AbsListView.LayoutParams(MP, WC)
        }
        val text = tv("", 15f).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(text, lp(MP, WC))

        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cat = tv("", 12f, C_MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val diff = tv("", 11f, C_ACCENT, true).apply { setPadding(dp(8), dp(2), dp(8), dp(2)) }
        meta.addView(cat, lp(0, WC, 1f))
        meta.addView(diff, lp(WC, WC).apply { marginStart = dp(8) })
        root.addView(meta, lp(MP, WC).apply { topMargin = dp(6) })
        return Row(root, text, cat, diff)
    }

    private fun diffColor(d: String) = when (d) {
        "easy" -> C_GOOD
        "normal" -> C_ACCENT
        "hard" -> Color.parseColor("#FFB020")
        "extreme" -> C_BAD
        else -> C_MUTED
    }

    // ================================================================== edit / add / delete

    /** [index] is a position in [all], or -1 to add a new phrase. */
    private fun showEditor(index: Int) {
        val editing = index >= 0
        val initial = if (editing) all[index] else PhraseItem(
            "",
            catFilter?.let { catNames[it] } ?: "General",
            if (diffFilter != "all") diffFilter else "normal"
        )

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val textField = inputBox("Phrase").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setText(initial.text)
        }
        box.addView(textField, lp(MP, WC))
        val catField = inputBox("Category (General)").apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(initial.category)
        }
        box.addView(catField, lp(MP, WC).apply { topMargin = dp(10) })

        box.addView(tv("Difficulty", 13f, C_MUTED).apply { setPadding(0, dp(14), 0, dp(6)) })
        var chosen = if (initial.difficulty in Phrases.DIFFICULTIES) initial.difficulty else "normal"
        val levels = Phrases.DIFFICULTIES.drop(1)
        val diffBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val levelChips = ArrayList<Pair<String, TextView>>()
        fun paintLevels() = levelChips.forEach { (d, c) -> styleChip(c, d == chosen) }
        levels.forEachIndexed { i, d ->
            val c = chip(d.replaceFirstChar { it.uppercase() }) { chosen = d; paintLevels() }.apply {
                textSize = 12f
                setPadding(dp(4), dp(9), dp(4), dp(9))
            }
            levelChips.add(d to c)
            diffBox.addView(c, lp(0, WC, 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        paintLevels()
        box.addView(diffBox, lp(MP, WC))

        val builder = AlertDialog.Builder(this)
            .setTitle(if (editing) "Edit phrase" else "Add phrase")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
        if (editing) builder.setNeutralButton("Delete", null)
        val dialog = builder.create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.setOnShowListener {
            // set here (not via the builder) so invalid input doesn't dismiss the dialog
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val t = textField.text.toString().replace(Regex("\\s*[\\r\\n]+\\s*"), " ").trim()
                if (t.isEmpty()) { toast("Type a phrase first"); return@setOnClickListener }
                val key = Phrases.key(t)
                if (all.indices.any { it != index && Phrases.key(all[it].text) == key }) {
                    toast("That phrase is already in the list"); return@setOnClickListener
                }
                val cat = catField.text.toString().trim().ifEmpty { "General" }
                val item = PhraseItem(t, cat, chosen)
                if (editing) all[index] = item else all.add(item)
                saveAndRefresh()
                val msg = when {
                    editing -> "Saved"
                    !shown.contains(all.size - 1) -> "Added (hidden by current filters)"
                    else -> "Added"
                }
                toast(msg)
                dialog.dismiss()
            }
            if (editing) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                    setTextColor(C_BAD)
                    setOnClickListener { if (deleteAt(index)) dialog.dismiss() }
                }
            }
        }
        dialog.show()
    }

    private fun deleteAt(index: Int): Boolean {
        if (all.size <= 1) { toast("Keep at least one phrase"); return false }
        all.removeAt(index)
        afterChange("Deleted")
        return true
    }

    private fun saveAndRefresh() {
        prefs.phrases = ArrayList(all)
        rebuildCategories()
        refilter(resetScroll = false)
    }

    private fun afterChange(message: String) {
        saveAndRefresh()
        toast(message)
    }

    // ================================================================== bulk tools

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Paste several phrases")
        m.menu.add(0, 2, 1, "Remove duplicates")
        m.menu.add(0, 3, 2, "Delete shown (${shown.size})")
        m.menu.add(0, 4, 3, "Export phrases")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> pasteSeveral()
                2 -> removeDuplicates()
                3 -> deleteShown()
                4 -> exportAll()
            }
            true
        }
        m.show()
    }

    @Suppress("DEPRECATION")
    private fun exportAll() {
        PhraseExport.chooseFormat(this, all.size) { f ->
            pendingExport = f
            try {
                startActivityForResult(PhraseExport.createIntent(f), REQ_EXPORT)
            } catch (_: Exception) {
                pendingExport = null
                toast("No file picker available")
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT) return
        if (resultCode != RESULT_OK) {
            pendingExport = null
            return
        }
        val uri = data?.data ?: run { pendingExport = null; return }
        val f = PhraseExport.resolveFormat(this, uri, pendingExport)
        pendingExport = null
        toast(if (PhraseExport.write(this, uri, f, ArrayList(all))) "Exported ${all.size} phrases" else "Could not write that file")
    }

    private fun pasteSeveral() {
        val et = inputBox("One per line:\nphrase | category | difficulty").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 13f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(tv("Category and difficulty are optional. Phrases already in the list are skipped.", 12f, C_MUTED).apply {
                setPadding(0, 0, 0, dp(8))
            })
            addView(et, lp(MP, WC))
        }
        AlertDialog.Builder(this)
            .setTitle("Paste several phrases")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Add") { _, _ ->
                val fresh = Phrases.mergeNew(all, Phrases.parseLines(et.text.toString()))
                if (fresh.isEmpty()) toast("Nothing new to add") else {
                    all.addAll(fresh)
                    afterChange("Added ${fresh.size}")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun removeDuplicates() {
        val before = all.size
        val unique = Phrases.dedupe(all)
        if (unique.size == before) { toast("No duplicates found"); return }
        all.clear()
        all.addAll(unique)
        afterChange("Removed ${before - unique.size} duplicates")
    }

    private fun deleteShown() {
        val n = shown.size
        when {
            n == 0 -> toast("Nothing to delete")
            n >= all.size -> toast("Keep at least one phrase — narrow the filters first")
            else -> AlertDialog.Builder(this)
                .setTitle("Delete $n phrases?")
                .setMessage("This removes exactly the phrases currently shown (search and filters applied). It can't be undone.")
                .setPositiveButton("Delete") { _, _ ->
                    val drop = shown.toHashSet()
                    val kept = all.filterIndexed { i, _ -> i !in drop }
                    all.clear()
                    all.addAll(kept)
                    afterChange("Deleted $n")
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    // ================================================================== building blocks

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Int) = v * resources.displayMetrics.density
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun hideKeyboard(v: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams =
        if (weight > 0f) LinearLayout.LayoutParams(w, h, weight) else LinearLayout.LayoutParams(w, h)

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpf(radiusDp)
            if (stroke != null) setStroke(dp(1), stroke)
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

    private fun inputBox(hint: String) = EditText(this).apply {
        this.hint = hint
        textSize = 15f
        setTextColor(C_TEXT)
        setHintTextColor(C_MUTED)
        background = rounded(C_FIELD, 12, C_STROKE)
        setPadding(dp(12), dp(11), dp(12), dp(11))
    }

    private fun roundBtn(label: String, onClick: (View) -> Unit) = TextView(this).apply {
        text = label
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(C_ACCENT)
        gravity = Gravity.CENTER
        background = ripple(C_ACCENT_DIM, 20)
        isClickable = true
        layoutParams = lp(dp(40), dp(40))
        setOnClickListener { onClick(it) }
    }

    private fun pillBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(C_BG)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(9), dp(16), dp(9))
        background = ripple(C_ACCENT, 20)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        setOnClickListener { onClick() }
        styleChip(this, false)
    }

    private fun styleChip(c: TextView, selected: Boolean) {
        c.setTextColor(if (selected) C_BG else C_TEXT)
        c.background = ripple(if (selected) C_ACCENT else C_FIELD, 18, if (selected) null else C_STROKE)
    }
}
