package app.phraselock

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal object AppUpdater {
    private const val RELEASE_API =
        "https://api.github.com/repos/OasisVee/Phraselock-android/releases/latest"

    fun check(activity: Activity) {
        Thread {
            try {
                val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PhraseLock-Android")
                }
                val release = try {
                    connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                } finally {
                    connection.disconnect()
                }

                val tag = release.optString("tag_name")
                val url = release.optString("html_url")
                val hasApk = release.optJSONArray("assets")?.let { assets ->
                    (0 until assets.length()).any { assets.getJSONObject(it).optString("name").endsWith(".apk") }
                } ?: false
                val currentVersion = activity.packageManager
                    .getPackageInfo(activity.packageName, 0).versionName.orEmpty()

                if (hasApk && url.isNotBlank() && isNewer(tag, currentVersion)) {
                    Handler(Looper.getMainLooper()).post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            AlertDialog.Builder(activity)
                                .setTitle("Update available")
                                .setMessage("PhraseLock $tag is available. Would you like to download it?")
                                .setPositiveButton("Download") { _, _ ->
                                    try {
                                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    } catch (e: Exception) {
                                        Diag.log(activity, "Could not open update page: ${e.message}")
                                    }
                                }
                                .setNegativeButton("Later", null)
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
                Diag.log(activity, "Update check failed: ${e.message}")
            }
        }.apply {
            name = "PhraseLock-update-check"
            isDaemon = true
            start()
        }
    }

    private fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        fun components(version: String): List<Int>? {
            val normalized = version.removePrefix("v").removePrefix("V")
            if (!normalized.matches(Regex("\\d+(\\.\\d+){1,3}"))) return null
            return normalized.split('.').map { it.toIntOrNull() ?: return null }
        }

        val remote = components(remoteTag) ?: return false
        val current = components(currentVersion) ?: return false
        for (index in 0 until maxOf(remote.size, current.size)) {
            val comparison = (remote.getOrElse(index) { 0 }).compareTo(current.getOrElse(index) { 0 })
            if (comparison != 0) return comparison > 0
        }
        return false
    }
}
