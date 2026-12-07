package com.tvhtv.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Result returned after validating and saving an uploaded local M3U playlist.
 */
data class M3uUploadResult(
    val ok: Boolean,
    val filename: String = "",
    val channelCount: Int = 0,
    val error: String = "",
)

/**
 * Embedded LAN Web Remote Control server on a dedicated port (8998), separate from
 * LanConfigServer (8989). Designed for TV boxes without a physical MENU key (e.g.
 * International Mi Box) and for convenient phone/PC control & multi-M3U management.
 */
class WebRemoteServer(
    private val statusProvider: () -> RemoteStatusSnapshot,
    private val channelsProvider: () -> List<RemoteChannelItem>,
    private val onKeyCommand: (String) -> Unit,
    private val onTuneChannel: (String) -> Boolean,
    private val m3uController: M3uWebController,
) {
    data class RemoteStatusSnapshot(
        val channelId: String,
        val channelNumber: String,
        val channelName: String,
        val programTitle: String,
        val osdName: String,
        val channelCount: Int,
        val uploadedM3uName: String,
        val appVersion: String,
    )

    data class RemoteChannelItem(
        val id: String,
        val number: String,
        val name: String,
        val group: String,
        val tuned: Boolean,
        val routeCount: Int = 1,
    )

    private val running = AtomicBoolean(false)
    private val activeClients = AtomicInteger(0)
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null

    fun start(): String? {
        if (running.get()) return currentUrl()
        val ip = LanConfigServer.findLanIpv4() ?: return null
        val srv = openServerSocket() ?: return null
        socket = srv
        running.set(true)
        val t = Thread({
            while (running.get()) {
                val client = try {
                    srv.accept()
                } catch (_: IOException) {
                    break
                }
                if (activeClients.incrementAndGet() > MAX_ACTIVE_CLIENTS) {
                    activeClients.decrementAndGet()
                    runCatching { client.close() }
                    continue
                }
                Thread {
                    try {
                        handleClient(client)
                    } finally {
                        activeClients.decrementAndGet()
                    }
                }.apply { isDaemon = true }.start()
            }
        }, "TvH-WebRemote").apply { isDaemon = true }
        acceptThread = t
        t.start()
        return "http://$ip:${srv.localPort}"
    }

    fun currentUrl(): String? {
        val srv = socket ?: return null
        val ip = LanConfigServer.findLanIpv4() ?: return null
        return "http://$ip:${srv.localPort}"
    }

    fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        acceptThread = null
    }

    private fun openServerSocket(): ServerSocket? {
        for (port in intArrayOf(DEFAULT_PORT, DEFAULT_PORT + 1, DEFAULT_PORT + 2, 0)) {
            runCatching {
                return ServerSocket(port).apply { reuseAddress = true }
            }
        }
        return null
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val reqLine = readLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]
            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""

            var contentLength = -1
            var rawFileNameHeader = ""
            var rawSourceNameHeader = ""
            while (true) {
                val hdr = readLine(input) ?: break
                if (hdr.isEmpty()) break
                val colon = hdr.indexOf(':')
                if (colon > 0) {
                    val key = hdr.substring(0, colon).trim().lowercase()
                    val value = hdr.substring(colon + 1).trim()
                    when (key) {
                        "content-length" -> contentLength = value.toIntOrNull() ?: -1
                        "x-file-name" -> rawFileNameHeader = value
                        "x-source-name" -> rawSourceNameHeader = value
                    }
                }
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    sendResponse(client, 200, "text/html; charset=UTF-8", REMOTE_HTML.toByteArray(StandardCharsets.UTF_8))
                }
                method == "GET" && path == "/api/status" -> {
                    sendJson(client, 200, buildStatusJson(statusProvider()))
                }
                method == "GET" && path == "/api/channels" -> {
                    val arr = JSONArray()
                    for (ch in channelsProvider()) {
                        arr.put(
                            JSONObject()
                                .put("id", ch.id)
                                .put("number", ch.number)
                                .put("name", ch.name)
                                .put("group", ch.group)
                                .put("tuned", ch.tuned)
                                .put("routes", ch.routeCount),
                        )
                    }
                    sendJson(client, 200, JSONObject().put("channels", arr))
                }
                method == "POST" && path == "/api/key" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES)
                    val params = parseForm(if (body != null && body.isNotEmpty()) String(body, StandardCharsets.UTF_8) else query)
                    val key = params["key"].orEmpty().trim().uppercase()
                    if (key.isEmpty()) {
                        sendJson(client, 400, JSONObject().put("ok", false).put("error", "缺少按键参数"))
                    } else {
                        onKeyCommand(key)
                        sendJson(client, 200, JSONObject().put("ok", true).put("key", key))
                    }
                }
                method == "POST" && path == "/api/tune" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES)
                    val params = parseForm(if (body != null && body.isNotEmpty()) String(body, StandardCharsets.UTF_8) else query)
                    val id = params["id"].orEmpty().trim()
                    val ok = id.isNotEmpty() && onTuneChannel(id)
                    sendJson(client, if (ok) 200 else 404, JSONObject().put("ok", ok))
                }
                method == "GET" && path == "/api/m3u-sources" -> {
                    sendJson(client, 200, m3uController.getSnapshot().toJson())
                }
                method == "POST" && path == "/api/m3u-sources/add-url" -> {
                    val body = readBody(input, contentLength, 65536) ?: ByteArray(0)
                    val params = parseForm(String(body, StandardCharsets.UTF_8))
                    val res = m3uController.addUrls(
                        name = params["name"].orEmpty().trim(),
                        rawUrls = params["url"].orEmpty(),
                    )
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/toggle" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES) ?: ByteArray(0)
                    val params = parseForm(String(body, StandardCharsets.UTF_8))
                    val res = m3uController.toggleSource(params["id"].orEmpty().trim())
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/move" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES) ?: ByteArray(0)
                    val params = parseForm(String(body, StandardCharsets.UTF_8))
                    val dir = params["dir"]?.toIntOrNull() ?: 0
                    val res = m3uController.moveSource(params["id"].orEmpty().trim(), dir)
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/delete" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES) ?: ByteArray(0)
                    val params = parseForm(String(body, StandardCharsets.UTF_8))
                    val res = m3uController.deleteSource(params["id"].orEmpty().trim())
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/settings" -> {
                    val body = readBody(input, contentLength, MAX_API_BYTES) ?: ByteArray(0)
                    val params = parseForm(String(body, StandardCharsets.UTF_8))
                    val groupMode = params["groupMode"]?.toIntOrNull()
                    val mergeDup = params["mergeDuplicates"]?.let { it == "true" || it == "1" }
                    val res = m3uController.updateSettings(groupMode, mergeDup)
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/upload-m3u" -> {
                    if (contentLength <= 0) {
                        sendJson(client, 400, JSONObject().put("ok", false).put("error", "上传文件为空"))
                        return
                    }
                    if (contentLength > MAX_M3U_UPLOAD_BYTES) {
                        sendJson(client, 413, JSONObject().put("ok", false).put("error", "M3U 文件过大（上限 12 MB）"))
                        return
                    }
                    val bytes = readBody(input, contentLength, MAX_M3U_UPLOAD_BYTES)
                    if (bytes == null || bytes.isEmpty()) {
                        sendJson(client, 400, JSONObject().put("ok", false).put("error", "未能读取上传数据"))
                        return
                    }
                    val filename = sanitizeFilename(decode(rawFileNameHeader))
                    val customName = decode(rawSourceNameHeader).trim().take(24)
                    val res = m3uController.uploadFile(customName, filename, bytes)
                    val obj = JSONObject()
                        .put("ok", res.ok)
                        .put("filename", res.filename)
                        .put("channels", res.channelCount)
                        .put("error", res.error)
                    sendJson(client, if (res.ok) 200 else 400, obj)
                }
                else -> {
                    sendResponse(client, 404, "text/plain; charset=UTF-8", "Not Found".toByteArray(StandardCharsets.UTF_8))
                }
            }
        } catch (_: Exception) {
            // Ignore transient client disconnect
        } finally {
            runCatching { client.close() }
        }
    }

    private fun buildStatusJson(st: RemoteStatusSnapshot): JSONObject = JSONObject()
        .put("channelId", st.channelId)
        .put("channelNumber", st.channelNumber)
        .put("channelName", st.channelName)
        .put("programTitle", st.programTitle)
        .put("osd", st.osdName)
        .put("channelCount", st.channelCount)
        .put("uploadedM3uName", st.uploadedM3uName)
        .put("appVersion", st.appVersion)

    private fun readBody(input: BufferedInputStream, contentLength: Int, maxBytes: Int): ByteArray? {
        if (contentLength <= 0) return ByteArray(0)
        if (contentLength > maxBytes) return null
        val buf = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(buf, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return if (read == contentLength) buf else buf.copyOf(read)
    }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > 8192) break
        }
        return out.toString("UTF-8")
    }

    private fun parseForm(body: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = decode(if (eq >= 0) pair.substring(0, eq) else pair)
            val v = if (eq >= 0) decode(pair.substring(eq + 1)) else ""
            map[k] = v
        }
        return map
    }

    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun sendJson(client: Socket, code: Int, json: JSONObject) {
        sendResponse(client, code, "application/json; charset=UTF-8", json.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendResponse(client: Socket, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)
        val out = client.getOutputStream()
        out.write(header)
        out.write(body)
        out.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8998
        const val MAX_M3U_UPLOAD_BYTES = 12 * 1024 * 1024
        private const val MAX_API_BYTES = 16 * 1024
        private const val MAX_ACTIVE_CLIENTS = 12

        fun sanitizeFilename(raw: String): String {
            val base = raw.trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[\\r\\n\\t\"<>|:*?]"), "")
                .take(80)
                .trim()
            return base.ifEmpty { "playlist.m3u" }
        }

        private val REMOTE_HTML = """<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>TvH-TV 网页遥控器</title>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;background:#0b1017;color:#eef3fa;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;touch-action:manipulation;user-select:none}
.wrap{max-width:440px;margin:0 auto;padding:14px 14px 28px}
.hdr{display:flex;align-items:center;justify-content:space-between;margin-bottom:10px}
.brand{font-size:17px;font-weight:700;letter-spacing:.3px;display:flex;align-items:center;gap:8px}
.dot{width:8px;height:8px;border-radius:50%;background:#3ddc84;box-shadow:0 0 8px #3ddc84}
.dot.off{background:#ff6b6b;box-shadow:none}
.ver{font-size:11px;color:#7f93ad;background:#141d2b;border:1px solid #223045;border-radius:99px;padding:3px 9px}
.now{background:#131b27;border:1px solid #223045;border-radius:12px;padding:11px 13px;margin-bottom:12px}
.now-top{display:flex;align-items:center;gap:8px}
.num{background:#1d2b3f;color:#6eb5ff;font-size:12px;font-weight:700;padding:2px 7px;border-radius:6px;min-width:30px;text-align:center}
.ch{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;flex:1}
.prog{font-size:12px;color:#8fa3be;margin-top:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.tabs{display:grid;grid-template-columns:repeat(3,1fr);gap:6px;background:#121a26;border:1px solid #202d41;border-radius:10px;padding:4px;margin-bottom:14px}
.tab{background:transparent;border:none;color:#8ea2bc;font-size:13px;font-weight:600;padding:8px 4px;border-radius:7px;cursor:pointer}
.tab.active{background:#23354f;color:#fff}
.panel{display:none}.panel.active{display:block}
.row4{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-bottom:12px}
.row3{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin-bottom:12px}
.row2{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;margin-bottom:12px}
button.btn{background:#151f2e;color:#e7eef8;border:1px solid #25344b;border-radius:11px;padding:12px 6px;font-size:13px;font-weight:600;cursor:pointer;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;transition:transform .06s,background .1s}
button.btn:active{transform:scale(.95);background:#253955}
button.btn.accent{background:#1e4a7a;border-color:#4b93e6;color:#fff}
button.btn.accent:active{background:#2a609c}
button.btn.danger{background:#2a1920;border-color:#5b2b36;color:#ff9aa8}
button.btn small{font-size:10px;color:#889db8;font-weight:500}
button.btn.accent small{color:#cfe6ff}
.dpad{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;margin:14px auto;max-width:300px}
.dpad button{height:64px;border-radius:16px;font-size:19px}
.dpad button.ok{background:#2a65a6;border-color:#5fa8f5;color:#fff;font-size:16px;font-weight:700;border-radius:50%}
.dpad button.ok:active{background:#3a7bc2}
.dpad button.sub{font-size:13px;color:#b8c8dc}
.sec-title{font-size:12px;color:#7e93ae;margin:12px 0 8px;display:flex;align-items:center;justify-content:space-between}
.numpad{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}
.numpad button{height:46px;font-size:16px}
.numpad .zero{grid-column:2}
.search,.inp{width:100%;background:#121a26;border:1px solid #27374f;border-radius:10px;color:#fff;padding:10px 12px;font-size:13.5px;margin-bottom:8px;user-select:text;font-family:inherit}
textarea.inp{min-height:62px;resize:vertical}
.search:focus,.inp:focus{outline:none;border-color:#5fa8f5}
.ch-list{max-height:62vh;overflow-y:auto;display:flex;flex-direction:column;gap:6px}
.ch-item{display:flex;align-items:center;gap:10px;background:#131c29;border:1px solid #212f44;border-radius:10px;padding:10px 12px;cursor:pointer;text-align:left;color:#eef3fa;width:100%}
.ch-item:active{background:#22354e}
.ch-item.tuned{border-color:#5fa8f5;background:#192a42}
.ch-item .cname{flex:1;font-size:14px;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.ch-item .cgroup{font-size:11px;color:#8297b2;background:#1b2638;padding:2px 7px;border-radius:99px;max-width:96px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.card{background:#131b27;border:1px solid #223045;border-radius:12px;padding:14px;margin-bottom:12px}
.card h3{margin:0 0 6px;font-size:14.5px}
.card p{margin:0 0 10px;font-size:12px;color:#8fa3be;line-height:1.5}
.policy{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-bottom:10px}
.pbox{background:#0d141f;border:1px solid #202d41;border-radius:9px;padding:8px}
.pbox .pl{font-size:11px;color:#8fa3be;margin-bottom:6px}
.seg{display:flex;gap:4px}
.seg button{flex:1;background:#152030;color:#9eb0c9;border:1px solid #25344b;border-radius:6px;padding:6px 3px;font-size:11px;cursor:pointer}
.seg button.on{background:#1e4a7a;border-color:#5fa8f5;color:#fff;font-weight:600}
.src-list{display:flex;flex-direction:column;gap:7px}
.src-item{background:#0e1520;border:1px solid #223045;border-radius:9px;padding:8px 9px;display:flex;align-items:center;gap:7px}
.src-item.off{opacity:.56}
.tag{font-size:10px;font-weight:600;padding:2px 6px;border-radius:5px;white-space:nowrap}
.tag.url{background:#153150;color:#7cc0ff}
.tag.file{background:#342a14;color:#e8be5a}
.src-meta{flex:1;min-width:0}
.src-name{font-size:12.5px;font-weight:600;color:#eef3fa;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.src-sub{font-size:10.5px;color:#7e93ae;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px}
.ops{display:flex;gap:4px}
.op{background:#152030;color:#c7d8ee;border:1px solid #2a3b55;border-radius:6px;padding:5px 7px;font-size:11px;cursor:pointer}
.op.on{background:#19446f;border-color:#5fa8f5;color:#fff}
.op.del{background:#311a21;border-color:#5f2d39;color:#ff9aa8}
.file-box{display:block;border:1.5px dashed #334a69;border-radius:10px;padding:14px 10px;text-align:center;background:#0e1520;cursor:pointer;margin-bottom:8px}
.file-box input{display:none}
.file-name{font-size:12.5px;color:#cfe2f8;margin-top:4px;word-break:break-all}
.msg{margin-top:8px;font-size:12px;min-height:16px;color:#7cc0ff}
.msg.err{color:#ff8b94}
.toast{position:fixed;left:50%;bottom:18px;transform:translateX(-50%);background:#1f324a;border:1px solid #4c8cd4;color:#fff;font-size:12.5px;padding:7px 14px;border-radius:99px;opacity:0;pointer-events:none;transition:opacity .18s}
.toast.show{opacity:1}
</style></head><body>
<div class="wrap">
  <div class="hdr">
    <div class="brand"><span class="dot" id="dot"></span>TvH-TV 遥控器</div>
    <span class="ver" id="ver">连接中…</span>
  </div>

  <div class="now">
    <div class="now-top">
      <span class="num" id="chNum">--</span>
      <span class="ch" id="chName">正在获取电视状态…</span>
    </div>
    <div class="prog" id="progTitle">同局域网即开即控</div>
  </div>

  <div class="tabs">
    <button class="tab active" onclick="switchTab('remote',this)">遥控器</button>
    <button class="tab" onclick="switchTab('channels',this)">频道直选</button>
    <button class="tab" onclick="switchTab('m3u',this)">直播源</button>
  </div>

  <div class="panel active" id="panel-remote">
    <div class="row4">
      <button class="btn accent" onclick="sendKey('MENU')">菜单<small>MENU</small></button>
      <button class="btn" onclick="sendKey('EPG')">节目单<small>EPG</small></button>
      <button class="btn" onclick="sendKey('CHANNELS')">频道<small>LIST</small></button>
      <button class="btn" onclick="sendKey('INFO')">信息<small>INFO</small></button>
    </div>

    <div class="dpad">
      <button class="btn sub" onclick="sendKey('BACK')">返回</button>
      <button class="btn" onclick="sendKey('UP')">▲</button>
      <button class="btn sub" onclick="sendKey('FAV')">收藏</button>
      <button class="btn" onclick="sendKey('LEFT')">◀</button>
      <button class="btn ok" onclick="sendKey('OK')">OK</button>
      <button class="btn" onclick="sendKey('RIGHT')">▶</button>
      <button class="btn sub" onclick="sendKey('REFRESH')">刷新</button>
      <button class="btn" onclick="sendKey('DOWN')">▼</button>
      <button class="btn sub" onclick="sendKey('CONFIG')">源配置</button>
    </div>

    <div class="row2">
      <button class="btn" onclick="sendKey('CH_DOWN')">频道 −</button>
      <button class="btn" onclick="sendKey('CH_UP')">频道 +</button>
    </div>

    <div class="row3">
      <button class="btn" onclick="sendKey('VOL_DOWN')">音量 −</button>
      <button class="btn" onclick="sendKey('MUTE')">静音</button>
      <button class="btn" onclick="sendKey('VOL_UP')">音量 +</button>
    </div>

    <div class="row3">
      <button class="btn" onclick="sendKey('RATIO')">画面比例</button>
      <button class="btn" onclick="sendKey('AUDIO')">切换音轨</button>
      <button class="btn" onclick="sendKey('SUB')">切换字幕</button>
    </div>

    <div class="sec-title"><span>数字选台</span><span>0 – 9</span></div>
    <div class="numpad">
      <button class="btn" onclick="sendKey('1')">1</button>
      <button class="btn" onclick="sendKey('2')">2</button>
      <button class="btn" onclick="sendKey('3')">3</button>
      <button class="btn" onclick="sendKey('4')">4</button>
      <button class="btn" onclick="sendKey('5')">5</button>
      <button class="btn" onclick="sendKey('6')">6</button>
      <button class="btn" onclick="sendKey('7')">7</button>
      <button class="btn" onclick="sendKey('8')">8</button>
      <button class="btn" onclick="sendKey('9')">9</button>
      <button class="btn zero" onclick="sendKey('0')">0</button>
    </div>
  </div>

  <div class="panel" id="panel-channels">
    <input class="search" id="chSearch" type="search" placeholder="搜索频道名称或分组…" oninput="renderChannels()">
    <div class="ch-list" id="chList"><div class="prog">正在加载频道列表…</div></div>
  </div>

  <div class="panel" id="panel-m3u">
    <div class="card">
      <h3>多 M3U 源列表与策略</h3>
      <p>可分别启用/停用、调整线路优先级，并随时切换分组方式与同名频道处理。</p>
      <div class="policy">
        <div class="pbox">
          <div class="pl">频道分组</div>
          <div class="seg">
            <button type="button" id="gm0" onclick="setPolicy(0,null)">按内容融合</button>
            <button type="button" id="gm1" onclick="setPolicy(1,null)">按来源隔离</button>
          </div>
        </div>
        <div class="pbox">
          <div class="pl">同名频道</div>
          <div class="seg">
            <button type="button" id="md1" onclick="setPolicy(null,true)">合并多线路</button>
            <button type="button" id="md0" onclick="setPolicy(null,false)">独立显示</button>
          </div>
        </div>
      </div>
      <div class="src-list" id="srcList"><div class="prog">正在加载直播源…</div></div>
    </div>

    <div class="card">
      <h3>添加远程 M3U 链接</h3>
      <input class="inp" id="urlName" placeholder="源名称（可选，如：谷豆单播）">
      <textarea class="inp" id="urlInput" placeholder="支持多行粘贴，每行一个 http/https 链接"></textarea>
      <button class="btn accent" style="width:100%;padding:11px" id="addUrlBtn" onclick="addUrls()">添加到电视</button>
      <div class="msg" id="urlMsg"></div>
    </div>

    <div class="card">
      <h3>上传本地 M3U 文件（支持多份）</h3>
      <input class="inp" id="fileName" placeholder="源名称（可选，默认文件名）">
      <label class="file-box">
        <input type="file" id="m3uFile" multiple accept=".m3u,.m3u8,.txt,.gz,audio/x-mpegurl,application/vnd.apple.mpegurl,text/plain" onchange="onFilePick(this)">
        <div style="font-size:13.5px;font-weight:600;color:#6eb5ff">点击选择本地 M3U 文件（可多选）</div>
        <div class="file-name" id="pickName">未选择文件</div>
      </label>
      <button class="btn accent" style="width:100%;padding:11px" id="uploadBtn" onclick="uploadM3u()">上传并加载到电视</button>
      <div class="msg" id="uploadMsg"></div>
    </div>
  </div>
</div>
<div class="toast" id="toast"></div>
<script>
let allChannels = [];
let toastTimer = null;
function showToast(t){
  const el=document.getElementById('toast');
  el.textContent=t;el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer=setTimeout(()=>el.classList.remove('show'),1400);
}
function switchTab(id, btn){
  document.querySelectorAll('.tab').forEach(b=>b.classList.remove('active'));
  document.querySelectorAll('.panel').forEach(p=>p.classList.remove('active'));
  btn.classList.add('active');
  document.getElementById('panel-'+id).classList.add('active');
  if(id==='channels') loadChannels();
  if(id==='m3u') loadSources();
}
async function sendKey(k){
  if(navigator.vibrate) try{navigator.vibrate(12)}catch(e){}
  try{
    const r = await fetch('/api/key',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'key='+encodeURIComponent(k)});
    if(r.ok){
      document.getElementById('dot').classList.remove('off');
      setTimeout(refreshStatus, 260);
    }
  }catch(e){
    document.getElementById('dot').classList.add('off');
    showToast('连接电视失败');
  }
}
async function refreshStatus(){
  try{
    const r = await fetch('/api/status');
    if(!r.ok) throw 0;
    const d = await r.json();
    document.getElementById('dot').classList.remove('off');
    document.getElementById('ver').textContent = 'v'+(d.appVersion||'')+' · '+(d.channelCount||0)+' 台';
    document.getElementById('chNum').textContent = d.channelNumber || '--';
    document.getElementById('chName').textContent = d.channelName || '未播放频道';
    document.getElementById('progTitle').textContent = d.programTitle || (d.osd && d.osd!=='NONE' ? ('当前界面：'+d.osd) : '直播播放中');
  }catch(e){
    document.getElementById('dot').classList.add('off');
  }
}
async function loadChannels(){
  try{
    const r = await fetch('/api/channels');
    const d = await r.json();
    allChannels = d.channels || [];
    renderChannels();
  }catch(e){
    document.getElementById('chList').innerHTML='<div class="prog">获取频道失败</div>';
  }
}
function renderChannels(){
  const q = (document.getElementById('chSearch').value||'').trim().toLowerCase();
  const list = q ? allChannels.filter(c=>(c.name||'').toLowerCase().includes(q)||(c.group||'').toLowerCase().includes(q)||(c.number||'').includes(q)) : allChannels;
  const el = document.getElementById('chList');
  if(!list.length){el.innerHTML='<div class="prog">没有匹配的频道</div>';return;}
  el.innerHTML = list.map(c=>'<button class="ch-item'+(c.tuned?' tuned':'')+'" onclick="tune(\''+c.id.replace(/'/g,"\\'")+'\')"><span class="num">'+(c.number||'-')+'</span><span class="cname">'+escHtml(c.name)+'</span>'+(c.routes>1?'<span class="cgroup">'+c.routes+'源</span>':'')+(c.group?'<span class="cgroup">'+escHtml(c.group)+'</span>':'')+'</button>').join('');
}
function escHtml(s){return (s||'').replace(/[&<>"]/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[m]));}
async function tune(id){
  if(navigator.vibrate) try{navigator.vibrate(14)}catch(e){}
  try{
    const r = await fetch('/api/tune',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'id='+encodeURIComponent(id)});
    if(r.ok){
      showToast('已切换频道');
      setTimeout(()=>{refreshStatus();loadChannels();}, 300);
    }
  }catch(e){showToast('切台失败');}
}
function renderSources(d){
  document.getElementById('gm0').className = d.groupMode===0?'on':'';
  document.getElementById('gm1').className = d.groupMode===1?'on':'';
  document.getElementById('md1').className = d.mergeDuplicates?'on':'';
  document.getElementById('md0').className = !d.mergeDuplicates?'on':'';
  const el=document.getElementById('srcList');
  const list=d.sources||[];
  if(!list.length){el.innerHTML='<div class="prog">尚未添加 M3U 直播源</div>';return;}
  el.innerHTML=list.map((s,i)=>'<div class="src-item'+(s.enabled?'':' off')+'">'+
    '<span class="tag '+(s.type===1?'file':'url')+'">'+(s.type===1?'本地':'链接')+'</span>'+
    '<div class="src-meta"><div class="src-name">'+escHtml(s.name)+'</div><div class="src-sub">'+escHtml(s.type===1?s.fileName:s.url)+'</div></div>'+
    '<div class="ops">'+
    '<button type="button" class="op'+(s.enabled?' on':'')+'" onclick="toggleSrc(\''+escHtml(s.id)+'\')">'+(s.enabled?'开':'关')+'</button>'+
    (i>0?'<button type="button" class="op" onclick="moveSrc(\''+escHtml(s.id)+'\',-1)">↑</button>':'')+
    (i<list.length-1?'<button type="button" class="op" onclick="moveSrc(\''+escHtml(s.id)+'\',1)">↓</button>':'')+
    '<button type="button" class="op del" onclick="delSrc(\''+escHtml(s.id)+'\',\''+escHtml(s.name)+'\')">删</button>'+
    '</div></div>').join('');
}
async function loadSources(){
  try{const r=await fetch('/api/m3u-sources');if(r.ok) renderSources(await r.json());}catch(e){}
}
async function postForm(url,obj){
  const body=Object.keys(obj).filter(k=>obj[k]!==null&&obj[k]!==undefined).map(k=>encodeURIComponent(k)+'='+encodeURIComponent(obj[k])).join('&');
  const r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body});
  return {ok:r.ok,data:await r.json()};
}
async function setPolicy(gm,md){
  const res=await postForm('/api/m3u-sources/settings',{groupMode:gm,mergeDuplicates:md});
  if(res.ok&&res.data.ok){renderSources(res.data);showToast('策略已更新');setTimeout(refreshStatus,500);}
}
async function toggleSrc(id){
  const res=await postForm('/api/m3u-sources/toggle',{id});
  if(res.ok&&res.data.ok){renderSources(res.data);showToast('已更新源状态');setTimeout(refreshStatus,600);}
}
async function moveSrc(id,dir){
  const res=await postForm('/api/m3u-sources/move',{id,dir});
  if(res.ok&&res.data.ok){renderSources(res.data);showToast('已调整优先级');}
}
async function delSrc(id,name){
  if(!confirm('确认删除直播源「'+name+'」吗？')) return;
  const res=await postForm('/api/m3u-sources/delete',{id});
  if(res.ok&&res.data.ok){renderSources(res.data);showToast('已删除');setTimeout(refreshStatus,600);}
}
async function addUrls(){
  const name=document.getElementById('urlName').value.trim();
  const url=document.getElementById('urlInput').value.trim();
  const msg=document.getElementById('urlMsg'),btn=document.getElementById('addUrlBtn');
  if(!url){msg.className='msg err';msg.textContent='请输入至少一个 M3U 链接';return;}
  btn.disabled=true;msg.className='msg';msg.textContent='正在添加…';
  try{
    const res=await postForm('/api/m3u-sources/add-url',{name,url});
    if(res.ok&&res.data.ok){
      renderSources(res.data);
      document.getElementById('urlName').value='';
      document.getElementById('urlInput').value='';
      msg.className='msg';msg.textContent='已添加 '+(res.data.added||1)+' 个源，电视正在加载';
      showToast('已添加 M3U 源');
      setTimeout(refreshStatus,800);
    }else{
      msg.className='msg err';msg.textContent=res.data.error||'添加失败';
    }
  }catch(e){msg.className='msg err';msg.textContent='网络请求失败';}
  finally{btn.disabled=false;}
}
function onFilePick(inp){
  const fs = inp.files ? Array.from(inp.files) : [];
  if(!fs.length){document.getElementById('pickName').textContent='未选择文件';return;}
  document.getElementById('pickName').textContent = fs.length===1 ? (fs[0].name + ' (' + (fs[0].size/1024).toFixed(1) + ' KB)') : ('已选 '+fs.length+' 个文件');
}
async function uploadM3u(){
  const inp = document.getElementById('m3uFile');
  const msg = document.getElementById('uploadMsg');
  const btn = document.getElementById('uploadBtn');
  const customName = document.getElementById('fileName').value.trim();
  const files = inp.files ? Array.from(inp.files) : [];
  if(!files.length){msg.className='msg err';msg.textContent='请先选择一个 .m3u 或 .m3u8 文件';return;}
  btn.disabled=true;btn.textContent='正在上传并解析…';msg.className='msg';msg.textContent='';
  let okCount=0,totalCh=0,lastErr='';
  try{
    for(const f of files){
      const hdrs={'X-File-Name':encodeURIComponent(f.name),'Content-Type':'application/octet-stream'};
      if(customName && files.length===1) hdrs['X-Source-Name']=encodeURIComponent(customName);
      const r = await fetch('/api/upload-m3u',{method:'POST',headers:hdrs,body:f});
      const d = await r.json();
      if(r.ok && d.ok){okCount++;totalCh+=(d.channels||0);}
      else{lastErr = d.error || '上传失败';}
    }
    if(okCount>0){
      msg.className='msg';
      msg.textContent='上传成功 '+okCount+' 份（共 '+totalCh+' 个频道）'+(lastErr?('，部分失败：'+lastErr):'，电视正在加载');
      showToast('M3U 已发送到电视');
      inp.value='';
      document.getElementById('fileName').value='';
      document.getElementById('pickName').textContent='未选择文件';
      await loadSources();
      setTimeout(()=>{refreshStatus();loadChannels();}, 700);
    }else{
      msg.className='msg err';
      msg.textContent=lastErr || '上传失败';
    }
  }catch(e){
    msg.className='msg err';msg.textContent='网络上传失败，请检查局域网连接';
  }finally{
    btn.disabled=false;btn.textContent='上传并加载到电视';
  }
}
document.addEventListener('keydown', e=>{
  if(e.target && (e.target.tagName==='INPUT'||e.target.tagName==='TEXTAREA')) return;
  const map={ArrowUp:'UP',ArrowDown:'DOWN',ArrowLeft:'LEFT',ArrowRight:'RIGHT',Enter:'OK',Backspace:'BACK',Escape:'BACK',m:'MENU',M:'MENU',g:'EPG',G:'EPG',i:'INFO',I:'INFO'};
  if(map[e.key]){e.preventDefault();sendKey(map[e.key]);}
  else if(e.key>='0'&&e.key<='9'){sendKey(e.key);}
});
refreshStatus();
setInterval(refreshStatus, 3000);
</script>
</body></html>"""
    }
}
