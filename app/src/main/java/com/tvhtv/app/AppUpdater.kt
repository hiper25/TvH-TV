package com.tvhtv.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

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

data class DownloadProgress(
    val percent: Int, // -1 = connecting / indeterminate, 0..100 = determinate
    val downloadedBytes: Long,
    val totalBytes: Long,
    val sourceLabel: String,
    val statusText: String,
)

/**
 * Lightweight GitHub Releases OTA checker and multi-mirror APK downloader/installer (zero extra dependencies).
 */
object AppUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/hiper25/TvH-TV/releases/latest"
    private val RELEASE_API_URLS = listOf(
        LATEST_RELEASE_API,
        "https://gh-proxy.com/$LATEST_RELEASE_API",
    )
    private val DOWNLOAD_MIRRORS = listOf(
        "加速节点 1" to "https://ghfast.top/",
        "加速节点 2" to "https://gh-proxy.com/",
        "加速节点 3" to "https://hk.gh-proxy.com/",
        "GitHub 直连" to "",
    )
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 15_000
    private const val MIN_VALID_APK_BYTES = 512L * 1024L
    private const val MAX_REDIRECTS = 5

    fun currentVersionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().ifBlank { "1.0.0" }
    }.getOrDefault("1.0.0")

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }

    /**
     * Checks GitHub Releases for a newer version than [currentVersion].
     * Automatically falls back to a China-accessible proxy if direct api.github.com fails.
     * Returns null when already up to date or when no release has been published yet (HTTP 404).
     */
    fun friendlyErrorMessage(e: Throwable?): String = when (e) {
        is SocketTimeoutException -> "连接超时，请检查网络后重试"
        is UnknownHostException -> "无法解析更新服务器域名，请检查网络连接"
        is ConnectException -> "无法连接到更新服务器，请检查网络连接"
        is SSLException -> "安全连接建立失败，请检查系统时间或网络环境"
        else -> {
            val msg = e?.message.orEmpty()
            when {
                msg.contains("timed out", ignoreCase = true) || msg.contains("timeout", ignoreCase = true) ->
                    "连接超时，请检查网络后重试"
                msg.contains("failed to connect", ignoreCase = true) ->
                    "无法连接到下载服务器，请检查网络后重试"
                msg.isNotBlank() && msg.any { it.code > 127 } -> msg
                else -> "下载更新失败，请检查网络后重试"
            }
        }
    }

    fun checkLatest(currentVersion: String): ReleaseInfo? {
        var lastError: Exception? = null
        for (endpoint in RELEASE_API_URLS) {
            try {
                return checkLatestFromEndpoint(endpoint, currentVersion)
            } catch (e: Exception) {
                Log.w("TvH-Update", "checkLatest failed on $endpoint: ${e.message}")
                lastError = e
            }
        }
        throw IOException(friendlyErrorMessage(lastError))
    }

    private fun checkLatestFromEndpoint(endpoint: String, currentVersion: String): ReleaseInfo? {
        val conn = openHttp(endpoint, accept = "application/vnd.github+json", readTimeoutMs = READ_TIMEOUT_MS)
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

    /**
     * Downloads the release APK with automatic fallback across China-friendly GitHub mirrors and direct GitHub.
     * Verifies ZIP/APK magic header and expected file size before accepting any mirror download.
     */
    fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (DownloadProgress) -> Unit,
    ): File {
        val baseDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.cacheDir
        } else {
            context.externalCacheDir ?: context.cacheDir
        }
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val partFile = File(dir, "TvH-TV-update.apk.part")
        val targetFile = File(dir, "TvH-TV-update.apk")
        if (targetFile.exists()) targetFile.delete()

        var lastError: Exception? = null
        for ((label, prefix) in DOWNLOAD_MIRRORS) {
            val candidateUrl = if (prefix.isEmpty()) release.apkUrl else "$prefix${release.apkUrl}"
            if (partFile.exists()) partFile.delete()
            onProgress(
                DownloadProgress(
                    percent = -1,
                    downloadedBytes = 0L,
                    totalBytes = release.apkSizeBytes,
                    sourceLabel = label,
                    statusText = "正在连接$label…",
                ),
            )
            try {
                downloadFromSingleSource(
                    url = candidateUrl,
                    sourceLabel = label,
                    expectedSizeBytes = release.apkSizeBytes,
                    partFile = partFile,
                    onProgress = onProgress,
                )
                if (!partFile.renameTo(targetFile)) {
                    throw IOException("保存安装包失败")
                }
                val finalSize = targetFile.length()
                onProgress(
                    DownloadProgress(
                        percent = 100,
                        downloadedBytes = finalSize,
                        totalBytes = finalSize,
                        sourceLabel = label,
                        statusText = "下载完成，正在拉起安装…",
                    ),
                )
                return targetFile
            } catch (e: Exception) {
                Log.w("TvH-Update", "download failed via $label: ${e.message}")
                lastError = e
                if (partFile.exists()) partFile.delete()
            }
        }
        throw IOException("所有节点均下载失败：${friendlyErrorMessage(lastError)}")
    }

    private fun downloadFromSingleSource(
        url: String,
        sourceLabel: String,
        expectedSizeBytes: Long,
        partFile: File,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        val conn = openHttp(url, accept = "application/octet-stream", readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS)
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IOException("$sourceLabel 返回异常（HTTP $status）")
            }
            val headerTotal = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val total = if (headerTotal > 0L) headerTotal else expectedSizeBytes.coerceAtLeast(0L)

            BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var downloaded = 0L
                    var headerChecked = false
                    var lastReportMs = 0L
                    var lastPct = -1
                    val headerBytes = ByteArray(4)
                    var headerCollected = 0

                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (!headerChecked) {
                            val need = minOf(4 - headerCollected, n)
                            System.arraycopy(buf, 0, headerBytes, headerCollected, need)
                            headerCollected += need
                            if (headerCollected == 4) {
                                headerChecked = true
                                // APK is a ZIP archive starting with PK\x03\x04
                                val isZip = headerBytes[0] == 0x50.toByte()
                                    && headerBytes[1] == 0x4B.toByte()
                                    && headerBytes[2] == 0x03.toByte()
                                    && headerBytes[3] == 0x04.toByte()
                                if (!isZip) {
                                    throw IOException("$sourceLabel 返回内容非有效安装包")
                                }
                            }
                        }
                        output.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        val pct = if (total > 0L) {
                            ((downloaded * 100L) / total).toInt().coerceIn(0, 99)
                        } else {
                            -1
                        }
                        if (pct != lastPct || now - lastReportMs >= 280L) {
                            lastPct = pct
                            lastReportMs = now
                            val sizeDesc = if (total > 0L) {
                                "${formatBytes(downloaded)} / ${formatBytes(total)}"
                            } else {
                                formatBytes(downloaded)
                            }
                            onProgress(
                                DownloadProgress(
                                    percent = pct,
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                    sourceLabel = sourceLabel,
                                    statusText = "$sourceLabel · $sizeDesc",
                                ),
                            )
                        }
                    }
                    output.flush()
                    if (!headerChecked || downloaded < MIN_VALID_APK_BYTES) {
                        throw IOException("$sourceLabel 下载不完整")
                    }
                    if (expectedSizeBytes > 0L && downloaded != expectedSizeBytes) {
                        throw IOException("$sourceLabel 文件大小校验不一致")
                    }
                }
            }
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
