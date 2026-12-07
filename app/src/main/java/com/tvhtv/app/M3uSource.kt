package com.tvhtv.app

import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Snapshot + mutation contract shared between LanConfigServer (8989) and WebRemoteServer (8998)
 * for managing multiple M3U sources, priority ordering, enable/disable toggles, and grouping policy.
 */
data class M3uWebSnapshot(
    val sources: List<M3uSource>,
    val groupMode: Int,
    val mergeDuplicates: Boolean,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        for (src in sources) arr.put(src.toJson())
        return JSONObject()
            .put("ok", true)
            .put("groupMode", groupMode)
            .put("mergeDuplicates", mergeDuplicates)
            .put("sources", arr)
    }
}

data class M3uActionResult(
    val ok: Boolean,
    val error: String = "",
    val addedCount: Int = 0,
    val snapshot: M3uWebSnapshot? = null,
) {
    fun toJson(): JSONObject {
        val obj = snapshot?.toJson() ?: JSONObject()
        obj.put("ok", ok)
        if (error.isNotEmpty()) obj.put("error", error)
        if (addedCount > 0) obj.put("added", addedCount)
        return obj
    }
}

interface M3uWebController {
    fun getSnapshot(): M3uWebSnapshot
    fun addUrls(name: String, rawUrls: String): M3uActionResult
    fun toggleSource(id: String): M3uActionResult
    fun moveSource(id: String, delta: Int): M3uActionResult
    fun deleteSource(id: String): M3uActionResult
    fun updateSettings(groupMode: Int?, mergeDuplicates: Boolean?): M3uActionResult
    fun uploadFile(customName: String, filename: String, bytes: ByteArray): M3uUploadResult
}

/**
 * Immutable descriptor for a single M3U playlist source (remote URL or uploaded local file).
 */
@Immutable
data class M3uSource(
    val id: String,
    val name: String,
    val type: Int,
    val url: String = "",
    val fileName: String = "",
    val enabled: Boolean = true,
) {
    val isFile: Boolean get() = type == TYPE_FILE
    val isUrl: Boolean get() = type == TYPE_URL

    fun displayName(): String {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return if (isFile) defaultNameFromFile(fileName) else defaultNameFromUrl(url)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("type", type)
        .put("url", url)
        .put("fileName", fileName)
        .put("enabled", enabled)

    companion object {
        const val TYPE_URL = 0
        const val TYPE_FILE = 1

        fun newId(): String = "m3u_" + UUID.randomUUID().toString().replace("-", "").take(10)

        fun defaultNameFromUrl(rawUrl: String): String {
            val uri = runCatching { Uri.parse(rawUrl) }.getOrNull()
            val seg = uri?.lastPathSegment.orEmpty()
                .replace(Regex("\\.(m3u8?|txt)$", RegexOption.IGNORE_CASE), "")
                .trim()
            val host = uri?.host.orEmpty().trim()
            return when {
                seg.isNotEmpty() && !seg.equals("live", ignoreCase = true) && !seg.equals("index", ignoreCase = true) -> seg.take(24)
                host.isNotEmpty() -> host.take(24)
                else -> "外部 M3U"
            }
        }

        fun defaultNameFromFile(rawName: String): String {
            val clean = rawName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("\\.(m3u8?|txt)$", RegexOption.IGNORE_CASE), "")
                .trim()
            return clean.ifEmpty { "本地 M3U" }.take(24)
        }

        fun fromJson(obj: JSONObject): M3uSource? {
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) return null
            val type = obj.optInt("type", TYPE_URL)
            val url = obj.optString("url", "").trim()
            val fileName = obj.optString("fileName", "").trim()
            if (type == TYPE_URL && url.isEmpty()) return null
            val rawName = obj.optString("name", "").trim()
            val name = rawName.ifEmpty {
                if (type == TYPE_FILE) defaultNameFromFile(fileName) else defaultNameFromUrl(url)
            }
            val enabled = obj.optBoolean("enabled", true)
            return M3uSource(
                id = id,
                name = name,
                type = if (type == TYPE_FILE) TYPE_FILE else TYPE_URL,
                url = url,
                fileName = fileName,
                enabled = enabled,
            )
        }

        fun listToJson(list: List<M3uSource>): String {
            val arr = JSONArray()
            for (src in list) arr.put(src.toJson())
            return arr.toString()
        }

        fun listFromJson(raw: String?): List<M3uSource> {
            if (raw.isNullOrBlank()) return emptyList()
            val out = ArrayList<M3uSource>()
            runCatching {
                val arr = JSONArray(raw)
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val src = fromJson(obj) ?: continue
                    if (seen.add(src.id)) out.add(src)
                }
            }
            return out
        }
    }
}

/**
 * Persistence and legacy migration helper for multi-M3U sources.
 */
object M3uSourceStore {
    private const val PREF_SOURCES_JSON = "m3u_sources_json"
    private const val PREF_MIGRATED = "m3u_sources_migrated"
    private const val DIR_NAME = "m3u_sources"
    private const val LEGACY_FILE_NAME = "uploaded_playlist.m3u"

    fun sourceDir(filesDir: File): File = File(filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun fileFor(filesDir: File, sourceId: String): File {
        val safeId = sourceId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(sourceDir(filesDir), "$safeId.m3u")
    }

    fun writeSourceBytes(filesDir: File, sourceId: String, bytes: ByteArray): File {
        val dir = sourceDir(filesDir)
        val safeId = sourceId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val tmp = File(dir, "$safeId.m3u.tmp")
        val dst = File(dir, "$safeId.m3u")
        tmp.outputStream().use { it.write(bytes) }
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
        return dst
    }

    fun deleteSourceFile(filesDir: File, sourceId: String) {
        runCatching { fileFor(filesDir, sourceId).delete() }
    }

    fun loadAndMigrate(prefs: SharedPreferences, filesDir: File): List<M3uSource> {
        if (!prefs.getBoolean(PREF_MIGRATED, false)) {
            val migrated = ArrayList<M3uSource>()
            val legacyUrl = prefs.getString("m3u_url", "").orEmpty().trim()
            if (legacyUrl.isNotEmpty()) {
                migrated.add(
                    M3uSource(
                        id = "m3u_legacy_url",
                        name = M3uSource.defaultNameFromUrl(legacyUrl),
                        type = M3uSource.TYPE_URL,
                        url = legacyUrl,
                        enabled = true,
                    ),
                )
            }
            val legacyFile = File(filesDir, LEGACY_FILE_NAME)
            if (legacyFile.exists() && legacyFile.length() > 0L) {
                val legacyName = prefs.getString("uploaded_m3u_name", "").orEmpty().ifBlank { "playlist.m3u" }
                val id = "m3u_legacy_file"
                val dst = fileFor(filesDir, id)
                val copied = runCatching {
                    legacyFile.copyTo(dst, overwrite = true)
                    true
                }.getOrDefault(false)
                if (copied && dst.exists() && dst.length() > 0L) {
                    migrated.add(
                        M3uSource(
                            id = id,
                            name = M3uSource.defaultNameFromFile(legacyName),
                            type = M3uSource.TYPE_FILE,
                            fileName = legacyName,
                            enabled = true,
                        ),
                    )
                    runCatching { legacyFile.delete() }
                }
            }
            prefs.edit()
                .putString(PREF_SOURCES_JSON, M3uSource.listToJson(migrated))
                .putBoolean(PREF_MIGRATED, true)
                .apply()
            return migrated
        }
        val raw = M3uSource.listFromJson(prefs.getString(PREF_SOURCES_JSON, null))
        val valid = raw.filter { src ->
            if (src.isFile) {
                val f = fileFor(filesDir, src.id)
                f.exists() && f.length() > 0L
            } else {
                src.url.isNotEmpty()
            }
        }
        if (valid.size != raw.size) {
            save(prefs, valid)
        }
        return valid
    }

    fun save(prefs: SharedPreferences, sources: List<M3uSource>) {
        val firstUrl = sources.firstOrNull { it.isUrl && it.enabled }?.url
            ?: sources.firstOrNull { it.isUrl }?.url.orEmpty()
        val firstFileName = sources.firstOrNull { it.isFile && it.enabled }?.fileName
            ?: sources.firstOrNull { it.isFile }?.fileName.orEmpty()
        prefs.edit()
            .putString(PREF_SOURCES_JSON, M3uSource.listToJson(sources))
            .putBoolean(PREF_MIGRATED, true)
            .putString("m3u_url", firstUrl)
            .putString("uploaded_m3u_name", firstFileName)
            .apply()
    }
}
