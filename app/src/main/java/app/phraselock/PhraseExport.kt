package app.phraselock

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Export formats that the importers in [Phrases] can read back (TXT / CSV / JSON). */
object PhraseExport {

    enum class Format(val label: String, val detail: String, val ext: String, val mime: String) {
        TXT("Text", "just the phrases, one per line", "txt", "text/plain"),
        CSV("CSV", "phrase, category, difficulty; opens in spreadsheets", "csv", "text/csv"),
        JSON("JSON", "keeps everything, easy to script with", "json", "application/json"),
    }

    fun fileName(f: Format): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return "phraselock-phrases-$day.${f.ext}"
    }

    /** Intent for the system "save as" picker. Result goes to onActivityResult with [uri] data. */
    fun createIntent(f: Format) = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = f.mime
        putExtra(Intent.EXTRA_TITLE, fileName(f))
    }

    fun chooseFormat(ctx: Context, count: Int, onPick: (Format) -> Unit) {
        val formats = Format.values()
        AlertDialog.Builder(ctx)
            .setTitle("Export $count phrases as")
            .setItems(formats.map { "${it.label} (.${it.ext}), ${it.detail}" }.toTypedArray()) { _, i ->
                onPick(formats[i])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Works out the format from the saved file's name when the remembered choice is gone. */
    fun resolveFormat(ctx: Context, uri: Uri, remembered: Format?): Format {
        if (remembered != null) return remembered
        var name = uri.lastPathSegment ?: ""
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        val n = name.lowercase()
        return Format.values().firstOrNull { n.endsWith("." + it.ext) } ?: Format.TXT
    }

    fun render(f: Format, items: List<PhraseItem>): String = when (f) {
        Format.TXT -> items.joinToString("\n", postfix = "\n") { it.text }
        Format.CSV -> "﻿" + (listOf("phrase,category,difficulty") +
            items.map { listOf(it.text, it.category, it.difficulty).joinToString(",") { v -> csv(v) } })
            .joinToString("\r\n", postfix = "\r\n")
        Format.JSON -> JSONArray().also { arr ->
            items.forEach {
                arr.put(JSONObject().put("phrase", it.text).put("category", it.category).put("difficulty", it.difficulty))
            }
        }.toString(2)
    }

    private fun csv(v: String) =
        if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v

    /** Writes [items] to [uri]. Returns false if the file couldn't be written. */
    fun write(ctx: Context, uri: Uri, f: Format, items: List<PhraseItem>): Boolean = try {
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(render(f, items).toByteArray(Charsets.UTF_8)) }
        true
    } catch (e: Exception) {
        false
    }
}
