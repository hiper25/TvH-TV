package com.tvhtv.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin local live stream recorder supporting both direct HTTP MPEG-TS streams
 * (Tvheadend / IPTV / UDPxy) and HLS (.m3u8) playlists, storing playable .ts recordings
 * in app-private external storage with a lightweight JSON metadata index.
 */
class LocalRecorder(context: Context) {

    data class LocalRecording(
        val id: String,
        val channelId: String,
        val channelName: String,
        val title: String,
        val startSec: Long,
        val stopSec: Long,
        val fileName: String,
        val sizeBytes: Long,
        val recording: Boolean,
    ) {
        val uuid: String get() = "$LOCAL_PREFIX$id"

        fun toDvrEntry(): Tvheadend.DvrEntry = Tvheadend.DvrEntry(
            uuid,
            "",
            channelId,
            channelName,
            title,
            "",
            STATUS_LOCAL,
            startSec,
            if (recording) System.currentTimeMillis() / 1000L else stopSec,
            recording,
            !recording,
            false,
        )
    }

    private val dir: File = (context.getExternalFilesDir("recordings")
        ?: File(context.filesDir, "recordings")).apply { mkdirs() }
    private val indexFile: File = File(dir, "recordings_index.json")

    private val lock = Any()
    private val stopFlag = AtomicBoolean(false)
    @Volatile
    private var activeThread: Thread? = null
    @Volatile
    private var activeRecord: LocalRecording? = null
    @Volatile
    private var activeBytesWritten: Long = 0L

    fun isRecording(): Boolean = activeRecord != null

    fun activeRecording(): LocalRecording? = activeRecord

    fun activeElapsedSec(): Long {
        val rec = activeRecord ?: return 0L
        return ((System.currentTimeMillis() / 1000L) - rec.startSec).coerceAtLeast(0L)
    }

    fun fileForUuid(uuid: String): File? {
        if (!isLocalUuid(uuid)) return null
        val id = uuid.removePrefix(LOCAL_PREFIX)
        synchronized(lock) {
            activeRecord?.takeIf { it.id == id }?.let {
                val f = File(dir, it.fileName)
                if (f.exists()) return f
            }
            val found = readIndexLocked().firstOrNull { it.id == id } ?: return null
            val f = File(dir, found.fileName)
            return if (f.exists()) f else null
        }
    }

    fun listAsDvrEntries(): List<Tvheadend.DvrEntry> {
        synchronized(lock) {
            val saved = readIndexLocked().filter { File(dir, it.fileName).exists() }
            val active = activeRecord
            val out = ArrayList<Tvheadend.DvrEntry>(saved.size + 1)
            if (active != null) {
                out.add(active.copy(sizeBytes = activeBytesWritten, recording = true).toDvrEntry())
            }
            for (r in saved) {
                if (active != null && r.id == active.id) continue
                out.add(r.copy(recording = false).toDvrEntry())
            }
            out.sortByDescending { it.start }
            return out
        }
    }

    fun startRecording(
        channelId: String,
        channelName: String,
        title: String,
        streamUrl: String,
        headers: Map<String, String>,
        onChanged: () -> Unit,
        onError: (String) -> Unit,
    ): LocalRecording {
        stopRecording()
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val nowSec = System.currentTimeMillis() / 1000L
        val safeName = channelName.replace(Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]"), "_").take(24).ifEmpty { "ch" }
        val fileName = "${safeName}_${nowSec}_${id.take(6)}.ts"
        val outFile = File(dir, fileName)
        val rec = LocalRecording(
            id = id,
            channelId = channelId,
            channelName = channelName,
            title = title.ifBlank { channelName },
            startSec = nowSec,
            stopSec = nowSec,
            fileName = fileName,
            sizeBytes = 0L,
            recording = true,
        )
        stopFlag.set(false)
        activeBytesWritten = 0L
        synchronized(lock) {
            activeRecord = rec
            val list = readIndexLocked().toMutableList()
            list.add(0, rec)
            writeIndexLocked(list)
        }
        onChanged()

        val t = Thread({
            var bytes = 0L
            var errMsg: String? = null
            try {
                val isHls = streamUrl.lowercase().let {
                    it.contains(".m3u8") || it.contains("format=m3u8") || it.contains("type=m3u8")
                }
                BufferedOutputStream(FileOutputStream(outFile), 65_536).use { out ->
                    if (isHls) {
                        bytes = recordHlsLoop(streamUrl, headers, out)
                    } else {
                        bytes = recordDirectStream(streamUrl, headers, out)
                    }
                    out.flush()
                }
            } catch (e: Exception) {
                if (!stopFlag.get()) {
                    Log.w(TAG, "Local recording error: ${e.message}")
                    errMsg = e.message ?: "本地录制中断"
                }
            } finally {
                val endSec = System.currentTimeMillis() / 1000L
                val finalSize = outFile.length().coerceAtLeast(bytes)
                synchronized(lock) {
                    if (activeRecord?.id == id) {
                        activeRecord = null
                    }
                    val list = readIndexLocked().toMutableList()
                    val idx = list.indexOfFirst { it.id == id }
                    if (finalSize < 4096L) {
                        outFile.delete()
                        if (idx >= 0) list.removeAt(idx)
                    } else {
                        val finalized = rec.copy(
                            stopSec = maxOf(endSec, rec.startSec + 1L),
                            sizeBytes = finalSize,
                            recording = false,
                        )
                        if (idx >= 0) list[idx] = finalized else list.add(0, finalized)
                    }
                    writeIndexLocked(list)
                }
                onChanged()
                if (errMsg != null) {
                    onError(errMsg)
                }
            }
        }, "TvH-LocalRec-$id")
        t.isDaemon = true
        activeThread = t
        t.start()
        return rec
    }

    fun stopRecording(): LocalRecording? {
        val current = activeRecord ?: return null
        stopFlag.set(true)
        val t = activeThread
        activeThread = null
        if (t != null && t !== Thread.currentThread()) {
            t.interrupt()
            runCatching { t.join(1_500L) }
        }
        return current
    }

    fun deleteRecording(uuid: String): Boolean {
        if (!isLocalUuid(uuid)) return false
        val id = uuid.removePrefix(LOCAL_PREFIX)
        if (activeRecord?.id == id) {
            stopRecording()
        }
        synchronized(lock) {
            val list = readIndexLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return false
            val removed = list.removeAt(idx)
            File(dir, removed.fileName).delete()
            writeIndexLocked(list)
            return true
        }
    }

    private fun openConnection(urlStr: String, headers: Map<String, String>): HttpURLConnection {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "TvH-TV/1.0")
            for ((k, v) in headers) {
                setRequestProperty(k, v)
            }
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("HTTP $code")
        }
        return conn
    }

    private fun recordDirectStream(
        urlStr: String,
        headers: Map<String, String>,
        out: BufferedOutputStream,
    ): Long {
        val conn = openConnection(urlStr, headers)
        var total = 0L
        val buf = ByteArray(32_768)
        try {
            BufferedInputStream(conn.inputStream, 65_536).use { input ->
                while (!stopFlag.get()) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        out.write(buf, 0, n)
                        total += n
                        activeBytesWritten = total
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return total
    }

    private fun recordHlsLoop(
        playlistUrl: String,
        headers: Map<String, String>,
        out: BufferedOutputStream,
    ): Long {
        var mediaUrl = playlistUrl
        val seenSegments = LinkedHashSet<String>()
        var total = 0L
        val buf = ByteArray(32_768)

        while (!stopFlag.get()) {
            val body = fetchText(mediaUrl, headers)
            val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
            // Resolve master playlist to highest-bandwidth variant once
            if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
                val variant = pickBestVariant(mediaUrl, lines)
                if (variant != null) {
                    mediaUrl = variant
                    continue
                }
            }
            var targetDurationSec = 4L
            val segments = ArrayList<String>()
            for (line in lines) {
                if (line.startsWith("#EXT-X-TARGETDURATION:")) {
                    targetDurationSec = line.substringAfter(':').toDoubleOrNull()?.toLong()?.coerceIn(1L, 12L) ?: 4L
                } else if (!line.startsWith("#")) {
                    segments.add(resolveUri(mediaUrl, line))
                }
            }
            var downloadedAny = false
            for (segUrl in segments) {
                if (stopFlag.get()) break
                if (!seenSegments.add(segUrl)) continue
                downloadedAny = true
                val conn = openConnection(segUrl, headers)
                try {
                    BufferedInputStream(conn.inputStream, 32_768).use { input ->
                        while (!stopFlag.get()) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                out.write(buf, 0, n)
                                total += n
                                activeBytesWritten = total
                            }
                        }
                    }
                    out.flush()
                } finally {
                    conn.disconnect()
                }
                if (seenSegments.size > 200) {
                    val iter = seenSegments.iterator()
                    repeat(50) { if (iter.hasNext()) { iter.next(); iter.remove() } }
                }
            }
            if (lines.any { it.startsWith("#EXT-X-ENDLIST") }) break
            val sleepMs = if (downloadedAny) (targetDurationSec * 500L).coerceIn(800L, 3_000L) else 1_500L
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                break
            }
        }
        return total
    }

    private fun fetchText(urlStr: String, headers: Map<String, String>): String {
        val conn = openConnection(urlStr, headers)
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun pickBestVariant(baseUrl: String, lines: List<String>): String? {
        var bestBw = -1L
        var bestUri: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val next = lines.getOrNull(i + 1)
                if (next != null && !next.startsWith("#") && bw >= bestBw) {
                    bestBw = bw
                    bestUri = resolveUri(baseUrl, next)
                }
            }
            i++
        }
        return bestUri
    }

    private fun resolveUri(baseUrl: String, ref: String): String =
        runCatching { URI.create(baseUrl).resolve(ref).toString() }.getOrDefault(ref)

    private fun readIndexLocked(): List<LocalRecording> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText())
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val fn = o.optString("fileName")
                    if (id.isEmpty() || fn.isEmpty()) continue
                    add(
                        LocalRecording(
                            id = id,
                            channelId = o.optString("channelId"),
                            channelName = o.optString("channelName"),
                            title = o.optString("title"),
                            startSec = o.optLong("startSec"),
                            stopSec = o.optLong("stopSec"),
                            fileName = fn,
                            sizeBytes = o.optLong("sizeBytes"),
                            recording = false,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeIndexLocked(list: List<LocalRecording>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("channelId", r.channelId)
                    put("channelName", r.channelName)
                    put("title", r.title)
                    put("startSec", r.startSec)
                    put("stopSec", r.stopSec)
                    put("fileName", r.fileName)
                    put("sizeBytes", r.sizeBytes)
                },
            )
        }
        val tmp = File(dir, "recordings_index.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(indexFile)
    }

    companion object {
        private const val TAG = "TvH-LocalRec"
        const val LOCAL_PREFIX = "local:"
        const val STATUS_LOCAL = "LOCAL"

        fun isLocalUuid(uuid: String?): Boolean = uuid != null && uuid.startsWith(LOCAL_PREFIX)
    }
}
