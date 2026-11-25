package app.phraselock

import android.graphics.Color
import java.util.Calendar
import kotlin.random.Random

data class PhraseItem(
    val text: String,
    val category: String = "General",
    val difficulty: String = "normal",
)

object Phrases {
    val DEFAULTS = listOf(
        PhraseItem("I choose discipline before distraction.", "Focus", "easy"),
        PhraseItem("I finish what matters before I open my apps.", "Discipline", "normal"),
        PhraseItem("Consistency is built one deliberate action at a time.", "Mindset", "hard"),
        PhraseItem("I will type this sentence exactly as written before continuing.", "Challenge", "extreme"),
    )

    val DIFFICULTIES = listOf("all", "easy", "normal", "hard", "extreme")
    private val WEIGHTS = mapOf("easy" to 1, "normal" to 2, "hard" to 3, "extreme" to 4)

    fun weight(d: String) = WEIGHTS[d.lowercase()] ?: 2
    private fun normDiff(d: String?): String {
        val x = d?.trim()?.lowercase() ?: return "normal"
        return if (WEIGHTS.containsKey(x)) x else "normal"
    }

    /** Key used to decide whether two phrases are duplicates (ignores case and surrounding spaces). */
    fun key(text: String) = text.trim().lowercase()

    /** Drops later duplicates, keeping the first occurrence of each phrase. */
    fun dedupe(items: List<PhraseItem>): List<PhraseItem> {
        val seen = HashSet<String>()
        return items.filter { seen.add(key(it.text)) }
    }

    /** The entries of [incoming] that aren't already in [existing] (and aren't repeated within [incoming]). */
    fun mergeNew(existing: List<PhraseItem>, incoming: List<PhraseItem>): List<PhraseItem> {
        val seen = HashSet<String>()
        existing.forEach { seen.add(key(it.text)) }
        return incoming.filter { seen.add(key(it.text)) }
    }

    // --- export (JSON / CSV re-import losslessly; TXT is phrases only) -------------
    fun toJson(items: List<PhraseItem>): String {
        val arr = org.json.JSONArray()
        items.forEach {
            arr.put(org.json.JSONObject().put("phrase", it.text).put("category", it.category).put("difficulty", it.difficulty))
        }
        return org.json.JSONObject().put("phrases", arr).toString(2)
    }

    private fun csvField(s: String) =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun toCsv(items: List<PhraseItem>): String =
        "phrase,category,difficulty\n" +
            items.joinToString("\n") { "${csvField(it.text)},${csvField(it.category)},${csvField(it.difficulty)}" } + "\n"

    fun toTxt(items: List<PhraseItem>): String = items.joinToString("\n") { it.text } + "\n"

    /** Bulk-paste format: one phrase per line, "phrase | category | difficulty" (last two optional). */
    fun toLines(items: List<PhraseItem>) =
        items.joinToString("\n") { "${it.text} | ${it.category} | ${it.difficulty}" }

    fun parseLines(text: String): List<PhraseItem> = text.lines().mapNotNull { line ->
        val l = line.trim()
        if (l.isEmpty() || l.startsWith("#")) return@mapNotNull null
        val parts = l.split("|").map { it.trim() }
        if (parts[0].isEmpty()) return@mapNotNull null
        PhraseItem(
            parts[0],
            parts.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: "General",
            normDiff(parts.getOrNull(2))
        )
    }

    // --- import (TXT / CSV / JSON, same formats as the Windows app) --------------
    fun parseImport(fileName: String, content: String): List<PhraseItem> {
        val c = content.removePrefix("\uFEFF")
        val n = fileName.lowercase()
        return try {
            when {
                n.endsWith(".json") -> parseJson(c)
                n.endsWith(".csv") -> parseCsv(c)
                n.endsWith(".txt") -> parseTxt(c)
                c.trimStart().let { it.startsWith("{") || it.startsWith("[") } -> parseJson(c)
                else -> parseTxt(c)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun parseTxt(c: String) = c.lines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { PhraseItem(it) }

    private fun org.json.JSONObject.strOr(key: String, def: String): String =
        if (isNull(key)) def else optString(key, def).trim().ifEmpty { def }

    private fun parseJson(c: String): List<PhraseItem> {
        val trimmed = c.trim()
        val arr = if (trimmed.startsWith("[")) org.json.JSONArray(trimmed)
        else org.json.JSONObject(trimmed).optJSONArray("phrases") ?: return emptyList()
        val out = ArrayList<PhraseItem>()
        for (i in 0 until arr.length()) {
            val v = arr.get(i)
            if (v is String) {
                if (v.isNotBlank()) out.add(PhraseItem(v.trim()))
            } else if (v is org.json.JSONObject) {
                val t = if (!v.isNull("phrase")) v.optString("phrase", "").trim()
                else if (!v.isNull("text")) v.optString("text", "").trim()
                else ""
                if (t.isNotEmpty()) out.add(PhraseItem(t, v.strOr("category", "General"), normDiff(v.strOr("difficulty", "normal"))))
            }
        }
        return out
    }

    private fun parseCsv(c: String): List<PhraseItem> {
        val out = ArrayList<PhraseItem>()
        for (row in csvRows(c)) {
            val first = row.getOrNull(0)?.trim() ?: continue
            if (first.isEmpty() || first.startsWith("#")) continue
            if (out.isEmpty() && first.lowercase() in setOf("phrase", "phrases", "sentence", "text")) continue
            out.add(
                PhraseItem(
                    first,
                    row.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: "General",
                    normDiff(row.getOrNull(2))
                )
            )
        }
        return out
    }

    private fun csvRows(c: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val f = StringBuilder()
        var quoted = false
        var i = 0
        while (i < c.length) {
            val ch = c[i]
            if (quoted && ch == '"' && i + 1 < c.length && c[i + 1] == '"') {
                f.append('"'); i++
            } else if (ch == '"') {
                quoted = !quoted
            } else if (!quoted && ch == ',') {
                row.add(f.toString()); f.setLength(0)
            } else if (!quoted && (ch == '\n' || ch == '\r')) {
                if (ch == '\r' && i + 1 < c.length && c[i + 1] == '\n') i++
                row.add(f.toString()); f.setLength(0)
                rows.add(row); row = ArrayList()
            } else {
                f.append(ch)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); rows.add(row) }
        return rows
    }

    // --- picking ---------------------------------------------------------------------
    fun active(p: Prefs): List<PhraseItem> {
        val all = p.phrases.ifEmpty { DEFAULTS }
        if (p.difficulty == "all") return all
        return all.filter { it.difficulty == p.difficulty }.ifEmpty { all }
    }

    fun pick(items: List<PhraseItem>, previous: String?, weighted: Boolean): PhraseItem {
        if (items.size == 1) return items[0]
        val cands = items.filter { it.text != previous }.ifEmpty { items }
        if (!weighted) return cands.random()
        val total = cands.sumOf { weight(it.difficulty) }
        var r = Random.nextInt(total)
        for (c in cands) {
            r -= weight(c.difficulty)
            if (r < 0) return c
        }
        return cands.last()
    }
}

data class LockTheme(val name: String, val bg: Int, val panel: Int, val accent: Int, val text: Int, val error: Int)

object Themes {
    val all = listOf(
        LockTheme("Midnight", Color.parseColor("#0B0F1A"), Color.parseColor("#151B2E"), Color.parseColor("#5B8CFF"), Color.parseColor("#E8ECF8"), Color.parseColor("#FF6B6B")),
        LockTheme("Cyber Red", Color.parseColor("#0D0A0F"), Color.parseColor("#1A1218"), Color.parseColor("#FF3B57"), Color.parseColor("#F5E9EC"), Color.parseColor("#FFB020")),
        LockTheme("Forest", Color.parseColor("#08120D"), Color.parseColor("#10201A"), Color.parseColor("#3DDC97"), Color.parseColor("#E6F4EC"), Color.parseColor("#FF8A65")),
        LockTheme("Paper", Color.parseColor("#F4F1EA"), Color.parseColor("#FFFFFF"), Color.parseColor("#222222"), Color.parseColor("#1A1A1A"), Color.parseColor("#C62828")),
    )
}

object Schedule {
    private fun mins(s: String, def: Int): Int {
        val p = s.split(":")
        val h = p.getOrNull(0)?.trim()?.toIntOrNull() ?: return def
        val m = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        return h.coerceIn(0, 23) * 60 + m.coerceIn(0, 59)
    }

    fun within(p: Prefs, now: Calendar = Calendar.getInstance()): Boolean {
        if (!p.scheduleEnabled) return true
        val dow = (now.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Monday = 0
        val cur = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val s = mins(p.scheduleStart, 0)
        val e = mins(p.scheduleEnd, 23 * 60 + 59)
        val inWindow = if (s <= e) cur in s..e else (cur >= s || cur <= e)
        return p.scheduleDays.contains(dow.toString()) && inWindow
    }
}
