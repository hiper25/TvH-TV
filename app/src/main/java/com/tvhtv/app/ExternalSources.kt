package com.tvhtv.app

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/**
 * Low-memory external M3U playlist & XMLTV (.xml / .xml.gz) streaming parsers.
 * Safe for 1GB RAM Android TV devices: streams directly without buffering giant XML files in RAM.
 */
object ExternalSources {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_M3U_LINES = 60_000

    data class XmltvResult(
        val programs: List<Tvheadend.Program>,
        val channelLogos: Map<String, String>,
    )

    private val ATTR_REGEX = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")

    private val TRAD_TO_SIMP = mapOf(
        '臺' to '台', '視' to '视', '衛' to '卫', '綜' to '综', '財' to '财', '經' to '经',
        '體' to '体', '戲' to '戏', '劇' to '剧', '聞' to '闻', '訊' to '讯', '國' to '国',
        '際' to '际', '電' to '电', '頻' to '频', '樂' to '乐', '愛' to '爱', '華' to '华',
        '鳳' to '凤', '無' to '无', '綫' to '线', '線' to '线', '粵' to '粤', '澳' to '澳',
        '門' to '门', '東' to '东', '廣' to '广', '蘇' to '苏', '浙' to '浙', '寧' to '宁',
        '遼' to '辽', '黑' to '黑', '龍' to '龙', '陝' to '陕', '雲' to '云', '貴' to '贵',
        '藝' to '艺', '影' to '影', '紀' to '纪', '錄' to '录', '兒' to '儿', '農' to '农',
        '軍' to '军', '防' to '防', '資' to '资', '語' to '语', '萬' to '万', '麗' to '丽',
        '實' to '实', '時' to '时', '報' to '报', '導' to '导', '網' to '网', '聯' to '联',
    )

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        val lower = withScheme.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw IllegalArgumentException("仅支持 http:// 或 https:// 地址")
        }
        return withScheme
    }

    fun fetchM3uChannels(
        rawUrl: String,
        startNumber: Int = 1,
        sourceId: String = "m3u",
        sourceName: String = "外部 M3U",
    ): List<Tvheadend.Channel> {
        val url = normalizeUrl(rawUrl)
        if (url.isEmpty()) return emptyList()
        val conn = openHttp(url)
        try {
            return parseM3uStream(
                conn.inputStream,
                startNumber = startNumber,
                defaultGroup = sourceName.ifBlank { "外部 M3U" },
                sourceId = sourceId,
                sourceName = sourceName.ifBlank { "外部 M3U" },
            )
        } finally {
            conn.disconnect()
        }
    }

    fun parseM3uFile(
        file: File,
        startNumber: Int = 1,
        defaultGroup: String = "本地 M3U",
        sourceId: String = "m3u_file",
        sourceName: String = defaultGroup,
    ): List<Tvheadend.Channel> {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return emptyList()
        FileInputStream(file).use { fis ->
            return parseM3uStream(
                fis,
                startNumber = startNumber,
                defaultGroup = defaultGroup.ifBlank { "本地 M3U" },
                sourceId = sourceId,
                sourceName = sourceName.ifBlank { "本地 M3U" },
            )
        }
    }

    fun parseM3uBytes(
        bytes: ByteArray,
        startNumber: Int = 1,
        defaultGroup: String = "本地 M3U",
        sourceId: String = "m3u_file",
        sourceName: String = defaultGroup,
    ): List<Tvheadend.Channel> {
        if (bytes.isEmpty()) return emptyList()
        ByteArrayInputStream(bytes).use { bis ->
            return parseM3uStream(
                bis,
                startNumber = startNumber,
                defaultGroup = defaultGroup.ifBlank { "本地 M3U" },
                sourceId = sourceId,
                sourceName = sourceName.ifBlank { "本地 M3U" },
            )
        }
    }

    fun parseM3uStream(
        rawStream: InputStream,
        startNumber: Int = 1,
        defaultGroup: String = "外部 M3U",
        sourceId: String = "m3u",
        sourceName: String = defaultGroup,
    ): List<Tvheadend.Channel> {
        val stream = maybeGunzip(rawStream)
        val cleanSourceId = sourceId.ifBlank { "m3u" }
        val cleanSourceName = sourceName.ifBlank { defaultGroup }
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            val result = ArrayList<Tvheadend.Channel>(128)
            val seenIds = HashSet<String>()
            var pendingName = ""
            var pendingTvgId = ""
            var pendingNumber = ""
            var pendingGroup = ""
            var pendingLogo = ""
            var autoNum = startNumber
            var linesRead = 0

            while (linesRead < MAX_M3U_LINES) {
                val rawLine = reader.readLine() ?: break
                linesRead++
                val line = rawLine.trim().trimStart('\uFEFF')
                if (line.isEmpty()) continue
                if (line.startsWith("#EXTINF", ignoreCase = true)) {
                    pendingTvgId = ""
                    pendingNumber = ""
                    pendingGroup = ""
                    pendingLogo = ""
                    val comma = line.lastIndexOf(',')
                    val header = if (comma >= 0) line.substring(0, comma) else line
                    pendingName = if (comma >= 0) line.substring(comma + 1).trim() else ""
                    for (m in ATTR_REGEX.findAll(header)) {
                        val k = m.groupValues[1].lowercase(Locale.ROOT)
                        val v = m.groupValues[2].trim()
                        when (k) {
                            "tvg-id" -> pendingTvgId = v
                            "tvg-name" -> if (pendingName.isEmpty()) pendingName = v
                            "tvg-chno", "channel-number" -> pendingNumber = v
                            "group-title" -> pendingGroup = v
                            "tvg-logo", "logo" -> {
                                val lv = v.lowercase(Locale.ROOT)
                                if (lv.startsWith("http://") || lv.startsWith("https://")) {
                                    pendingLogo = v
                                }
                            }
                        }
                    }
                } else if (!line.startsWith("#")) {
                    val lower = line.lowercase(Locale.ROOT)
                    if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("rtsp://")) {
                        val name = pendingName.ifEmpty { "频道 $autoNum" }
                        val num = pendingNumber.ifEmpty { autoNum.toString() }
                        autoNum++
                        val tag = pendingGroup.ifEmpty { defaultGroup }
                        val id = "m3u_" + stableHash("$cleanSourceId|$name|$line")
                        if (seenIds.add(id)) {
                            result.add(
                                Tvheadend.Channel(
                                    id,
                                    num,
                                    name,
                                    listOf(tag),
                                    line,
                                    pendingTvgId,
                                    pendingLogo,
                                    cleanSourceId,
                                    cleanSourceName,
                                    null,
                                ),
                            )
                        }
                    }
                    pendingName = ""
                    pendingTvgId = ""
                    pendingNumber = ""
                    pendingGroup = ""
                    pendingLogo = ""
                }
            }
            return result
        }
    }

    private val QUALITY_SUFFIX_REGEX = Regex(
        """(\s*[\(\[（【]?\s*(高清|标清|超清|普清|HD|FHD|SD|1080P|720P)\s*[\)\]）】]?)+$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Conservative normalized key for merging duplicate channels across multiple sources:
     * folds Traditional->Simplified Chinese, strips generic HD/SD quality tags, spaces and hyphens,
     * while preserving channel numbers, "+", "4K", "8K", and regional descriptors so distinct
     * channels (e.g. CCTV-5 vs CCTV-5+, CCTV-4 vs CCTV-4K) are never wrongly merged.
     */
    fun normalizeChannelMergeKey(rawName: String): String {
        val stripped = QUALITY_SUFFIX_REGEX.replace(rawName.trim(), "").trim()
        val sb = StringBuilder(stripped.length)
        for (ch in stripped) {
            val mapped = TRAD_TO_SIMP[ch] ?: ch
            if (mapped.isWhitespace() || mapped == '-' || mapped == '_' || mapped == '·' || mapped == '•') continue
            sb.append(mapped.lowercaseChar())
        }
        return sb.toString()
    }

    /**
     * Assembles final channel list from raw Tvheadend + enabled M3U channels according to:
     * - groupMode: M3U_GROUP_MERGE (original group-title) or M3U_GROUP_BY_SOURCE (isolated per source)
     * - mergeDuplicates: true (aggregate identical channels into multi-route failover entries)
     *                    or false (keep every source channel independent with sourceName preserved)
     */
    fun assembleChannels(
        rawChannels: List<Tvheadend.Channel>,
        groupMode: Int,
        mergeDuplicates: Boolean,
        maxTotal: Int = 8000,
    ): List<Tvheadend.Channel> {
        if (rawChannels.isEmpty()) return emptyList()

        fun tagsFor(ch: Tvheadend.Channel): List<String> {
            return if (groupMode == TvUiState.M3U_GROUP_BY_SOURCE) {
                val srcLabel = ch.sourceName.ifBlank { if (ch.isExternal()) "外部 M3U" else "Tvheadend" }
                listOf(srcLabel)
            } else {
                if (ch.tags.isNotEmpty()) ch.tags
                else listOf(ch.sourceName.ifBlank { if (ch.isExternal()) "外部 M3U" else "其他" })
            }
        }

        if (!mergeDuplicates) {
            val out = ArrayList<Tvheadend.Channel>(minOf(rawChannels.size, maxTotal))
            val usedNums = HashSet<String>(rawChannels.size)
            var autoNum = 1
            for (ch in rawChannels) {
                if (out.size >= maxTotal) break
                val preferredNum = ch.number.trim()
                val assignedNum = if (preferredNum.isNotEmpty() && usedNums.add(preferredNum)) {
                    preferredNum
                } else {
                    while (!usedNums.add(autoNum.toString())) autoNum++
                    autoNum.toString()
                }
                out.add(ch.withMetadata(assignedNum, tagsFor(ch), ch.routes))
            }
            return out
        }

        // Merge duplicate channels by conservative normalized name into multi-route entries
        class Acc(
            val primary: Tvheadend.Channel,
            val tags: LinkedHashSet<String>,
            val routes: ArrayList<Tvheadend.ChannelRoute>,
            val seenRouteKeys: HashSet<String>,
            var bestLogo: String,
            var bestTvgId: String,
        )

        val buckets = LinkedHashMap<String, Acc>(rawChannels.size)
        for (ch in rawChannels) {
            val norm = normalizeChannelMergeKey(ch.name)
            val key = norm.ifEmpty { ch.id }
            val chTags = tagsFor(ch)
            val existing = buckets[key]
            if (existing == null) {
                if (buckets.size >= maxTotal) continue
                val routeList = ArrayList<Tvheadend.ChannelRoute>(2)
                val routeKeys = HashSet<String>()
                for (r in ch.routes) {
                    val rk = if (r.isExternal()) r.streamUrl else "tvh:${r.rawChannelId}"
                    if (routeKeys.add(rk)) routeList.add(r)
                }
                buckets[key] = Acc(
                    primary = ch,
                    tags = LinkedHashSet(chTags),
                    routes = routeList,
                    seenRouteKeys = routeKeys,
                    bestLogo = ch.logoUrl,
                    bestTvgId = ch.tvgId,
                )
            } else {
                existing.tags.addAll(chTags)
                for (r in ch.routes) {
                    val rk = if (r.isExternal()) r.streamUrl else "tvh:${r.rawChannelId}"
                    if (existing.seenRouteKeys.add(rk)) existing.routes.add(r)
                }
                if (existing.bestLogo.isEmpty() && ch.logoUrl.isNotEmpty()) existing.bestLogo = ch.logoUrl
                if (existing.bestTvgId.isEmpty() && ch.tvgId.isNotEmpty()) existing.bestTvgId = ch.tvgId
            }
        }

        val out = ArrayList<Tvheadend.Channel>(buckets.size)
        val usedNums = HashSet<String>(buckets.size)
        var autoNum = 1
        for (acc in buckets.values) {
            val preferredNum = acc.primary.number.trim()
            val assignedNum = if (preferredNum.isNotEmpty() && usedNums.add(preferredNum)) {
                preferredNum
            } else {
                while (!usedNums.add(autoNum.toString())) autoNum++
                autoNum.toString()
            }
            out.add(
                Tvheadend.Channel(
                    acc.primary.id,
                    assignedNum,
                    acc.primary.name,
                    ArrayList(acc.tags),
                    acc.primary.streamUrl,
                    acc.bestTvgId,
                    acc.bestLogo,
                    acc.primary.sourceId,
                    acc.primary.sourceName,
                    acc.routes,
                ),
            )
        }
        return out
    }

    fun fetchXmltvGuide(
        rawUrl: String,
        channels: List<Tvheadend.Channel>,
        startEpochSec: Long,
        endEpochSec: Long,
    ): XmltvResult {
        val url = normalizeUrl(rawUrl)
        if (url.isEmpty() || channels.isEmpty() || startEpochSec >= endEpochSec) {
            return XmltvResult(emptyList(), emptyMap())
        }

        // Build fast lookup tables from exact tvgId, exact lowercase name, and normalized name
        val byTvgId = HashMap<String, MutableList<String>>(channels.size * 2)
        val byExactName = HashMap<String, MutableList<String>>(channels.size * 2)
        val byNormName = HashMap<String, MutableList<String>>(channels.size * 2)

        for (ch in channels) {
            if (ch.tvgId.isNotEmpty()) {
                byTvgId.getOrPut(ch.tvgId.lowercase(Locale.ROOT)) { ArrayList(2) }.add(ch.id)
                val normId = normalizeChannelKey(ch.tvgId)
                if (normId.isNotEmpty()) {
                    byNormName.getOrPut(normId) { ArrayList(2) }.add(ch.id)
                }
            }
            val exact = ch.name.trim().lowercase(Locale.ROOT)
            if (exact.isNotEmpty()) {
                byExactName.getOrPut(exact) { ArrayList(2) }.add(ch.id)
            }
            val norm = normalizeChannelKey(ch.name)
            if (norm.isNotEmpty()) {
                byNormName.getOrPut(norm) { ArrayList(2) }.add(ch.id)
            }
        }

        val xmlChanToAppChans = HashMap<String, LinkedHashSet<String>>()
        val channelLogos = HashMap<String, String>()
        val programs = ArrayList<Tvheadend.Program>(1024)
        val seenKeys = HashSet<String>()

        fun matchXmlId(xmlId: String, candidate: String) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) return
            val lower = trimmed.lowercase(Locale.ROOT)
            val targets = xmlChanToAppChans.getOrPut(xmlId) { LinkedHashSet() }
            byTvgId[lower]?.let { targets.addAll(it) }
            byExactName[lower]?.let { targets.addAll(it) }
            val norm = normalizeChannelKey(trimmed)
            if (norm.isNotEmpty()) {
                byNormName[norm]?.let { targets.addAll(it) }
            }
        }

        val conn = openHttp(url)
        try {
            val stream = maybeGunzip(conn.inputStream)
            stream.use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, "UTF-8")

                var event = parser.eventType
                var curXmlChanId: String? = null
                var curXmlIcon = ""
                var curProgChan: String? = null
                var curProgStart = Long.MIN_VALUE
                var curProgStop = Long.MIN_VALUE
                var curProgTitle = ""
                var curProgDesc = ""

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            when (parser.name) {
                                "channel" -> {
                                    curXmlChanId = parser.getAttributeValue(null, "id")?.trim()
                                    curXmlIcon = ""
                                    if (!curXmlChanId.isNullOrEmpty()) {
                                        matchXmlId(curXmlChanId, curXmlChanId)
                                    }
                                }
                                "display-name" -> {
                                    val xmlId = curXmlChanId
                                    if (!xmlId.isNullOrEmpty()) {
                                        matchXmlId(xmlId, safeNextText(parser))
                                    }
                                }
                                "icon" -> {
                                    if (!curXmlChanId.isNullOrEmpty() && curXmlIcon.isEmpty()) {
                                        val src = parser.getAttributeValue(null, "src")?.trim().orEmpty()
                                        val lowerSrc = src.lowercase(Locale.ROOT)
                                        if (lowerSrc.startsWith("http://") || lowerSrc.startsWith("https://")) {
                                            curXmlIcon = src
                                        }
                                    }
                                }
                                "programme" -> {
                                    val xmlCh = parser.getAttributeValue(null, "channel")?.trim()
                                    val start = parseXmltvTime(parser.getAttributeValue(null, "start"))
                                    val stop = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                                    if (!xmlCh.isNullOrEmpty()
                                        && start != Long.MIN_VALUE
                                        && stop > start
                                        && start < endEpochSec
                                        && stop > startEpochSec
                                    ) {
                                        // Allow direct match even if <channel> block wasn't present
                                        if (!xmlChanToAppChans.containsKey(xmlCh)) {
                                            matchXmlId(xmlCh, xmlCh)
                                        }
                                        val matched = xmlChanToAppChans[xmlCh]
                                        if (!matched.isNullOrEmpty()) {
                                            curProgChan = xmlCh
                                            curProgStart = start
                                            curProgStop = stop
                                            curProgTitle = ""
                                            curProgDesc = ""
                                        } else {
                                            curProgChan = null
                                        }
                                    } else {
                                        curProgChan = null
                                    }
                                }
                                "title" -> {
                                    if (curProgChan != null && curProgTitle.isEmpty()) {
                                        curProgTitle = safeNextText(parser).trim()
                                    }
                                }
                                "desc", "sub-title" -> {
                                    if (curProgChan != null && curProgDesc.isEmpty()) {
                                        curProgDesc = safeNextText(parser).trim()
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            when (parser.name) {
                                "channel" -> {
                                    val xmlId = curXmlChanId
                                    if (!xmlId.isNullOrEmpty() && curXmlIcon.isNotEmpty()) {
                                        xmlChanToAppChans[xmlId]?.forEach { appChId ->
                                            if (!channelLogos.containsKey(appChId)) {
                                                channelLogos[appChId] = curXmlIcon
                                            }
                                        }
                                    }
                                    curXmlChanId = null
                                    curXmlIcon = ""
                                }
                                "programme" -> {
                                    val xmlCh = curProgChan
                                    if (xmlCh != null) {
                                        val title = curProgTitle.ifEmpty { "未命名节目" }
                                        val targets = xmlChanToAppChans[xmlCh]
                                        if (targets != null) {
                                            for (appChId in targets) {
                                                val key = "$appChId|$curProgStart|$curProgStop"
                                                if (seenKeys.add(key)) {
                                                    val progId = "xmltv_" + stableHash("$key|$title")
                                                    programs.add(
                                                        Tvheadend.Program(
                                                            progId,
                                                            appChId,
                                                            title,
                                                            curProgDesc,
                                                            curProgStart,
                                                            curProgStop,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                        curProgChan = null
                                    }
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (e: Exception) {
            if (e is IOException) throw e
            throw IOException("解析外部 XMLTV 节目单失败：${e.message ?: "格式错误"}", e)
        } finally {
            conn.disconnect()
        }
        return XmltvResult(programs, channelLogos)
    }

    private fun safeNextText(parser: XmlPullParser): String =
        runCatching { parser.nextText() }.getOrDefault("")

    private fun openHttp(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        for (hop in 0 until MAX_REDIRECTS) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "TvH-TV/1.0")
                setRequestProperty("Accept-Encoding", "gzip")
            }
            val status = conn.responseCode
            if (status in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("重定向目标为空（HTTP $status）")
                current = URL(URL(current), loc).toExternalForm()
                continue
            }
            if (status !in 200..299) {
                conn.disconnect()
                throw IOException("拉取外部地址失败（HTTP $status）")
            }
            return conn
        }
        throw IOException("外部地址重定向次数过多")
    }

    private fun maybeGunzip(raw: InputStream): InputStream {
        val pb = PushbackInputStream(BufferedInputStream(raw, 16 * 1024), 2)
        val b0 = pb.read()
        val b1 = pb.read()
        if (b0 == -1) return pb
        if (b1 != -1) pb.unread(b1)
        pb.unread(b0)
        return if (b0 == 0x1F && b1 == 0x8B) {
            GZIPInputStream(pb, 16 * 1024)
        } else {
            pb
        }
    }

    private fun parseXmltvTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return Long.MIN_VALUE
        val s = raw.trim()
        if (s.length < 14) return Long.MIN_VALUE
        val basePart = s.substring(0, 14)
        val rest = s.substring(14).trim()
        val tz = when {
            rest.isEmpty() -> TimeZone.getDefault()
            rest.equals("Z", ignoreCase = true) || rest.equals("UTC", ignoreCase = true) -> TimeZone.getTimeZone("UTC")
            rest.length >= 5 && (rest[0] == '+' || rest[0] == '-') -> {
                val hh = rest.substring(1, 3)
                val mm = rest.substring(3, 5)
                TimeZone.getTimeZone("GMT${rest[0]}$hh:$mm")
            }
            else -> TimeZone.getDefault()
        }
        return runCatching {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
                timeZone = tz
                isLenient = false
            }
            (fmt.parse(basePart)?.time ?: Long.MIN_VALUE) / 1000L
        }.getOrDefault(Long.MIN_VALUE)
    }

    internal fun normalizeChannelKey(name: String): String {
        val sb = StringBuilder(name.length)
        var i = 0
        while (i < name.length) {
            val c = name[i]
            // Drop parenthesized tags like （高清） / (HD) / [粤]
            if (c == '(' || c == '（' || c == '[') {
                val close = when (c) {
                    '(' -> ')'
                    '（' -> '）'
                    else -> ']'
                }
                val end = name.indexOf(close, i + 1)
                if (end > i) {
                    i = end + 1
                    continue
                }
            }
            val mapped = TRAD_TO_SIMP[c] ?: c
            if (mapped.isLetterOrDigit()) {
                sb.append(mapped.lowercaseChar())
            }
            i++
        }
        var out = sb.toString()
        // Strip trailing quality/format suffixes and normalize CCTV-1 / CCTV1
        out = out
            .replace("超高清", "")
            .replace("高清", "")
            .replace("超清", "")
            .replace("标清", "")
            .replace("综合", "")
            .replace("频道", "")
            .replace("uhd", "")
            .replace("fhd", "")
            .replace("hd", "")
        // Normalize cctv01 -> cctv1
        if (out.startsWith("cctv0") && out.length > 5 && out[5].isDigit()) {
            out = "cctv" + out.substring(5)
        }
        return out
    }

    private fun stableHash(text: String): String {
        var h = 0x811c9dc5.toInt()
        for (i in text.indices) {
            h = h xor text[i].code
            h *= 0x01000193
        }
        return Integer.toHexString(h)
    }
}
