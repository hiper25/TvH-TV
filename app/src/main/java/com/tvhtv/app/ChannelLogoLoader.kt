package com.tvhtv.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight zero-dependency channel logo loader with bounded memory LruCache and disk cache.
 * Supports Tvheadend authenticated imagecache URLs, external M3U tvg-logo, and XMLTV <icon>.
 */
object ChannelLogoLoader {
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 7_000
    private const val MAX_LOGO_BYTES = 1024 * 1024 // 1 MB safety cap
    private const val MAX_DECODE_WIDTH = 160
    private const val MAX_DECODE_HEIGHT = 96
    private const val MAX_REDIRECTS = 4
    private const val DISK_TTL_MS = 7L * 24L * 3600L * 1000L
    private const val MAX_DISK_FILES = 260
    private const val FAIL_COOLDOWN_MS = 30L * 60L * 1000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "TvH-Logo").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private val memCacheBytes: Int = run {
        val sixteenth = (Runtime.getRuntime().maxMemory() / 16L).toInt()
        sixteenth.coerceIn(2 * 1024 * 1024, 6 * 1024 * 1024)
    }

    private val memCache = object : LruCache<String, ImageBitmap>(memCacheBytes) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width * value.height * 4).coerceAtLeast(1024)
    }

    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = HashMap<String, MutableList<(ImageBitmap?) -> Unit>>()
    private val pruneScheduled = AtomicBoolean(false)

    @Volatile
    private var tvheadendRef: Tvheadend? = null

    fun setTvheadend(server: Tvheadend?) {
        tvheadendRef = server
        failedAt.clear()
    }

    fun getCached(url: String): ImageBitmap? {
        if (url.isEmpty()) return null
        return memCache.get(url)
    }

    fun load(context: Context, url: String, onResult: (ImageBitmap?) -> Unit) {
        if (url.isEmpty()) {
            onResult(null)
            return
        }
        memCache.get(url)?.let {
            onResult(it)
            return
        }
        val prevFail = failedAt[url]
        if (prevFail != null && System.currentTimeMillis() - prevFail < FAIL_COOLDOWN_MS) {
            onResult(null)
            return
        }

        val appCtx = context.applicationContext
        synchronized(inFlight) {
            val waiters = inFlight[url]
            if (waiters != null) {
                waiters.add(onResult)
                return
            }
            inFlight[url] = mutableListOf(onResult)
        }

        executor.execute {
            val bitmap = runCatching { fetchAndDecode(appCtx, url) }.getOrNull()
            if (bitmap != null) {
                memCache.put(url, bitmap)
                failedAt.remove(url)
            } else {
                failedAt[url] = System.currentTimeMillis()
            }
            val callbacks = synchronized(inFlight) { inFlight.remove(url) }
            if (callbacks != null) {
                mainHandler.post {
                    for (cb in callbacks) cb(bitmap)
                }
            }
        }
    }

    private fun fetchAndDecode(context: Context, url: String): ImageBitmap? {
        val cacheDir = File(context.cacheDir, "logos")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val diskFile = File(cacheDir, sha256Hex(url) + ".img")
        val now = System.currentTimeMillis()

        if (diskFile.exists() && diskFile.length() > 0L && now - diskFile.lastModified() < DISK_TTL_MS) {
            val decoded = decodeFileScaled(diskFile)
            if (decoded != null) return decoded.asImageBitmap()
            diskFile.delete()
        }

        val raw = downloadLogoBytes(url) ?: return null
        if (raw.size < 16) return null
        val decoded = decodeBytesScaled(raw) ?: return null

        runCatching {
            val tmp = File(cacheDir, diskFile.name + ".part")
            FileOutputStream(tmp).use { it.write(raw) }
            tmp.renameTo(diskFile)
            maybePruneDiskCache(cacheDir)
        }
        return decoded.asImageBitmap()
    }

    private fun downloadLogoBytes(url: String): ByteArray? {
        val tvh = tvheadendRef
        if (tvh != null && tvh.isSameOriginUrl(url)) {
            return runCatching { tvh.fetchIconBytes(url, MAX_LOGO_BYTES) }.getOrNull()
        }
        var current = url
        for (hop in 0 until MAX_REDIRECTS) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "TvH-TV/1.0")
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            try {
                val status = conn.responseCode
                if (status in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) return null
                    current = URL(URL(current), loc).toExternalForm()
                    continue
                }
                if (status !in 200..299) return null
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream(8192)
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (out.size() + n > MAX_LOGO_BYTES) return null
                        out.write(buf, 0, n)
                    }
                    return out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun decodeFileScaled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun decodeBytesScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun computeSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= MAX_DECODE_WIDTH || height / (sample * 2) >= MAX_DECODE_HEIGHT) {
            sample *= 2
        }
        return sample
    }

    private fun maybePruneDiskCache(dir: File) {
        if (!pruneScheduled.compareAndSet(false, true)) return
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
            if (files.size <= MAX_DISK_FILES) return
            files.sortBy { it.lastModified() }
            val deleteCount = files.size - (MAX_DISK_FILES - 40)
            for (i in 0 until deleteCount) {
                files[i].delete()
            }
        }
        pruneScheduled.set(false)
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }
}

/**
 * Displays a channel logo when available; renders nothing (zero gap) while loading or if unavailable.
 */
@Composable
fun ChannelLogoImage(
    url: String,
    maxWidth: Dp,
    maxHeight: Dp,
    trailingSpace: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    if (url.isEmpty()) return
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(ChannelLogoLoader.getCached(url)) }

    LaunchedEffect(url) {
        if (bitmap == null) {
            ChannelLogoLoader.load(context, url) { loaded ->
                if (loaded != null) bitmap = loaded
            }
        }
    }

    val bmp = bitmap ?: return
    Image(
        bitmap = bmp,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .widthIn(max = maxWidth)
            .heightIn(max = maxHeight),
    )
    if (trailingSpace > 0.dp) {
        Spacer(Modifier.width(trailingSpace))
    }
}
