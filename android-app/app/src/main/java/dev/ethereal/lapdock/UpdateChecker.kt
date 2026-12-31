package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val version: String, val url: String)

enum class UpdateStatus { AVAILABLE, UP_TO_DATE, FAILED }

data class UpdateCheckResult(val status: UpdateStatus, val info: UpdateInfo? = null)

object UpdateChecker {

    private const val TAG = "UpdateChecker"

    const val RELEASES_API =
        "https://api.github.com/repos/ethereal-kardia/linux-lapdock/releases/latest"

    fun fetchLatest(): UpdateInfo? {
        return try {
            val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "EtherealLapdock")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
                if (tag.isEmpty()) return null
                val assets = json.optJSONArray("assets") ?: JSONArray()
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    val url = asset.optString("browser_download_url", "")
                    if (name.endsWith(".apk") && url.startsWith("https://")) {
                        return UpdateInfo(version = tag, url = url)
                    }
                }
                null
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchLatest failed", e)
            null
        }
    }

    fun isNewer(currentVersion: String, latestVersion: String): Boolean {
        val cur = parseVersion(currentVersion)
        val latest = parseVersion(latestVersion)
        if (cur == null || latest == null) return false
        val len = maxOf(cur.size, latest.size)
        for (i in 0 until len) {
            val c = cur.getOrElse(i) { 0 }
            val l = latest.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseVersion(raw: String): IntArray? {
        val core = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
        if (core.isEmpty()) return null
        val parts = core.split('.').map { it.trim() }
        val nums = parts.map { it.toIntOrNull() ?: return null }
        return nums.toIntArray()
    }

    fun checkDetailed(currentVersion: String): UpdateCheckResult {
        val info = fetchLatest() ?: return UpdateCheckResult(UpdateStatus.FAILED)
        return if (isNewer(currentVersion, info.version)) {
            UpdateCheckResult(UpdateStatus.AVAILABLE, info)
        } else {
            UpdateCheckResult(UpdateStatus.UP_TO_DATE, info)
        }
    }

    fun download(context: Context, url: String): File? {
        return try {
            val dir = File(context.cacheDir, "update").apply { mkdirs() }
            val tmp = File(dir, "ethereal-lapdock.apk.tmp")
            val final = File(dir, "ethereal-lapdock.apk")
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "EtherealLapdock")
            conn.connectTimeout = 8000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
                tmp.outputStream().use { out ->
                    conn.inputStream.use { input -> input.copyTo(out) }
                }
            } finally {
                conn.disconnect()
            }
            if (tmp.length() <= 0) {
                tmp.delete()
                return null
            }
            if (final.exists()) final.delete()
            if (!tmp.renameTo(final)) {
                tmp.delete()
                return null
            }
            final
        } catch (e: Exception) {
            Log.w(TAG, "download failed", e)
            null
        }
    }

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}