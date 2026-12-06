package com.tvhtv.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

@Immutable
data class ReleaseInfo(
    val tag: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val htmlUrl: String,
)

/**
 * Lightweight GitHub Releases OTA checker and APK downloader/installer (zero extra dependencies).
 */
object AppUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/hiper25/TvH-TV/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5

    fun currentVersionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().ifBlank { "1.0.0" }
    }.getOrDefault("1.0.0")

    /**
     * Checks GitHub Releases for a newer version than [currentVersion].
     * Returns null when already up to date or when no release has been published yet (HTTP 404).
     */
    fun checkLatest(currentVersion: String): ReleaseInfo? {
        val conn = openHttp(LATEST_RELEASE_API, accept = "application/vnd.github+json", readTimeoutMs = READ_TIMEOUT_MS)
        try {
            val status = conn.responseCode
            if (status == 404) return null
            if (status !in 200..299) {
                throw IOException("检查更新失败（HTTP $status）")
            }
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream(8192)
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    if (out.size() + n > 512 * 1024) break
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
            val json = JSONObject(body)
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null

            val tag = json.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null
            val remoteVer = tag.removePrefix("v").removePrefix("V").trim()
            if (compareVersions(remoteVer, currentVersion) <= 0) return null

            val title = json.optString("name", "").trim().ifEmpty { tag }
            val notes = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "").trim()
            var apkUrl = ""
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "").lowercase(Locale.ROOT)
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "").trim()
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }
            if (apkUrl.isEmpty()) return null

            return ReleaseInfo(
                tag = tag,
                versionName = remoteVer,
                title = title,
                notes = notes,
                apkUrl = apkUrl,
                apkSizeBytes = apkSize,
                htmlUrl = htmlUrl,
            )
        } finally {
            conn.disconnect()
        }
    }

    fun downloadApk(
        context: Context,
        url: String,
        onProgress: (percent: Int) -> Unit,
    ): File {
        val baseDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.cacheDir
        } else {
            context.externalCacheDir ?: context.cacheDir
        }
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val partFile = File(dir, "TvH-TV-update.apk.part")
        val targetFile = File(dir, "TvH-TV-update.apk")
        if (partFile.exists()) partFile.delete()
        if (targetFile.exists()) targetFile.delete()

        val conn = openHttp(url, accept = "application/octet-stream", readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS)
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IOException("下载安装包失败（HTTP $status）")
            }
            val total = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            BufferedInputStream(conn.inputStream, 16 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (!partFile.renameTo(targetFile)) {
                throw IOException("保存安装包失败")
            }
            onProgress(100)
            return targetFile
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Launches the Android system package installer for [apkFile].
     * Returns true if the installer started, or false if the user was redirected to grant install permission first.
     */
    fun installApk(activity: Activity, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            && !activity.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { activity.startActivity(permIntent) }
            return false
        }

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(intent)
        return true
    }

    internal fun compareVersions(a: String, b: String): Int {
        val pa = a.removePrefix("v").removePrefix("V").split('.')
        val pb = b.removePrefix("v").removePrefix("V").split('.')
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val na = pa.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
            val nb = pb.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
            if (na != nb) return na.compareTo(nb)
        }
        return 0
    }

    private fun openHttp(initialUrl: String, accept: String, readTimeoutMs: Int): HttpURLConnection {
        var current = initialUrl
        for (hop in 0 until MAX_REDIRECTS) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "TvH-TV/1.0")
                setRequestProperty("Accept", accept)
            }
            val status = conn.responseCode
            if (status in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("更新地址重定向为空（HTTP $status）")
                current = URL(URL(current), loc).toExternalForm()
                continue
            }
            return conn
        }
        throw IOException("更新地址重定向次数过多")
    }
}
