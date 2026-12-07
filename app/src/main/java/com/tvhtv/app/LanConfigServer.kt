package com.tvhtv.app

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight embedded LAN HTTP configuration server for phone QR-code setup.
 * Listens on port 8989 (distinct from WebRemoteServer on 8998).
 * Starts ONLY while the Connect/Setup card is visible and stops immediately on close.
 */
class LanConfigServer(
    private val currentConfigProvider: () -> ConfigSnapshot,
    private val onApplyConfig: (ConfigSnapshot) -> Unit,
    private val onUploadM3u: (filename: String, bytes: ByteArray) -> M3uUploadResult,
    private val onDeleteM3u: () -> Unit,
) {
    data class ConfigSnapshot(
        val address: String,
        val user: String,
        val password: String,
        val profile: String,
        val m3uUrl: String,
        val xmltvUrl: String,
        val uploadedM3uName: String = "",
        val webRemoteUrl: String? = null,
    )

    private val running = AtomicBoolean(false)
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null

    fun start(): String? {
        if (running.get()) return currentUrl()
        val ip = findLanIpv4() ?: return null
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
                Thread { handleClient(client) }.apply { isDaemon = true }.start()
            }
        }, "TvH-LanConfig").apply { isDaemon = true }
        acceptThread = t
        t.start()
        return "http://$ip:${srv.localPort}"
    }

    fun currentUrl(): String? {
        val srv = socket ?: return null
        val ip = findLanIpv4() ?: return null
        return "http://$ip:${srv.localPort}"
    }

    fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        acceptThread = null
    }

    private fun openServerSocket(): ServerSocket? {
        for (port in intArrayOf(8989, 8990, 0)) {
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
            val path = parts[1].substringBefore('?')

            var contentLength = -1
            var rawFileNameHeader = ""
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
                    }
                }
            }

            when {
                method == "POST" && path == "/save" -> {
                    val len = contentLength.coerceIn(0, 65536)
                    val bodyBytes = readExact(input, len)
                    val form = parseForm(String(bodyBytes, StandardCharsets.UTF_8))
                    val snap = ConfigSnapshot(
                        address = form["address"].orEmpty().trim(),
                        user = form["user"].orEmpty().trim(),
                        password = form["password"].orEmpty(),
                        profile = form["profile"].orEmpty().trim().ifEmpty { "pass" },
                        m3uUrl = form["m3uUrl"].orEmpty().trim(),
                        xmltvUrl = form["xmltvUrl"].orEmpty().trim(),
                    )
                    onApplyConfig(snap)
                    sendHtml(client, renderSavedPage())
                }
                method == "POST" && path == "/api/upload-m3u" -> {
                    if (contentLength <= 0) {
                        sendJson(client, 400, JSONObject().put("ok", false).put("error", "上传文件为空"))
                        return
                    }
                    if (contentLength > WebRemoteServer.MAX_M3U_UPLOAD_BYTES) {
                        sendJson(client, 413, JSONObject().put("ok", false).put("error", "M3U 文件过大（上限 12 MB）"))
                        return
                    }
                    val bytes = readExact(input, contentLength)
                    if (bytes.isEmpty()) {
                        sendJson(client, 400, JSONObject().put("ok", false).put("error", "未能读取上传数据"))
                        return
                    }
                    val filename = WebRemoteServer.sanitizeFilename(decode(rawFileNameHeader))
                    val res = onUploadM3u(filename, bytes)
                    val obj = JSONObject()
                        .put("ok", res.ok)
                        .put("filename", res.filename)
                        .put("channels", res.channelCount)
                        .put("error", res.error)
                    sendJson(client, if (res.ok) 200 else 400, obj)
                }
                method == "POST" && path == "/api/delete-m3u" -> {
                    onDeleteM3u()
                    sendJson(client, 200, JSONObject().put("ok", true))
                }
                else -> {
                    sendHtml(client, renderFormPage(currentConfigProvider()))
                }
            }
        } catch (_: Exception) {
            // Ignore transient client disconnect
        } finally {
            runCatching { client.close() }
        }
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val bodyBytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(bodyBytes, read, length - read)
            if (n <= 0) break
            read += n
        }
        return if (read == length) bodyBytes else bodyBytes.copyOf(read)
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

    private fun sendHtml(client: Socket, html: String) {
        sendRaw(client, 200, "text/html; charset=UTF-8", html.toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendJson(client: Socket, code: Int, json: JSONObject) {
        sendRaw(client, code, "application/json; charset=UTF-8", json.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendRaw(client: Socket, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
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

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun renderFormPage(cfg: ConfigSnapshot): String {
        val curUploaded = if (cfg.uploadedM3uName.isNotEmpty()) {
            """<div class="badge" id="curM3u"><span>当前已上传：<b>${esc(cfg.uploadedM3uName)}</b></span><button type="button" class="del" onclick="deleteM3u()">清除</button></div>"""
        } else {
            """<div class="badge" id="curM3u" style="display:none"><span></span><button type="button" class="del" onclick="deleteM3u()">清除</button></div>"""
        }
        val remoteHint = if (!cfg.webRemoteUrl.isNullOrEmpty()) {
            """<div class="foot">需要手机操控电视？<a href="${esc(cfg.webRemoteUrl)}" target="_blank">打开网页遥控器 (${esc(cfg.webRemoteUrl)})</a></div>"""
        } else ""
        return """<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>TvH-TV 扫码配置</title>
<style>
body{margin:0;background:#0d121a;color:#eef3fa;font-family:-apple-system,system-ui,sans-serif;padding:20px 16px}
.card{max-width:460px;margin:0 auto;background:#141c28;border:1px solid #243044;border-radius:12px;padding:20px}
h1{font-size:18px;margin:0 0 6px;color:#fff}
p{font-size:13px;color:#8fa0b8;margin:0 0 16px;line-height:1.5}
label{display:block;font-size:12px;color:#9eb0c9;margin:12px 0 4px}
input{width:100%;box-sizing:border-box;background:#0b1017;border:1px solid #2b384e;border-radius:8px;color:#fff;padding:10px 12px;font-size:14px}
input:focus{outline:none;border-color:#5fa8f5}
.row{display:flex;gap:10px}.row>div{flex:1}
.sec{font-size:12px;color:#5fa8f5;margin:18px 0 6px;padding-top:12px;border-top:1px solid #222e40;font-weight:600}
button.primary{width:100%;margin-top:16px;background:#5fa8f5;color:#0a1320;border:none;border-radius:8px;padding:12px;font-size:15px;font-weight:600;cursor:pointer}
.upload-box{background:#0b1017;border:1px dashed #314764;border-radius:10px;padding:12px;margin-top:8px}
.upload-row{display:flex;gap:8px;align-items:center}
.upload-row input[type=file]{padding:7px 8px;font-size:12.5px}
.btn-up{white-space:nowrap;background:#224c7a;color:#fff;border:1px solid #4c8fd6;border-radius:8px;padding:9px 13px;font-size:13px;font-weight:600;cursor:pointer}
.btn-up:disabled{opacity:.6}
.badge{display:flex;align-items:center;justify-content:space-between;gap:8px;background:#102235;border:1px solid #294c73;border-radius:8px;padding:8px 10px;margin-bottom:8px;font-size:12px;color:#b8d9fb}
.del{background:#321b22;color:#ff9aa8;border:1px solid #5f2d39;border-radius:6px;padding:4px 9px;font-size:12px;cursor:pointer}
.msg{margin-top:8px;font-size:12px;color:#7cc0ff;min-height:16px}
.msg.err{color:#ff8b94}
.foot{margin-top:16px;padding-top:12px;border-top:1px solid #222e40;font-size:12px;color:#8fa0b8;text-align:center}
.foot a{color:#6eb5ff;text-decoration:none}
</style></head><body>
<div class="card">
<h1>TvH-TV 局域网配置</h1>
<p>可填 Tvheadend、外部 M3U 链接，或直接上传本地 M3U 文件（支持搭配外部 XMLTV 补全节目单）。</p>
<form method="post" action="/save">
<label>Tvheadend 服务器地址（可选）</label>
<input name="address" value="${esc(cfg.address)}" placeholder="192.168.1.100:9981">
<div class="row">
<div><label>用户名</label><input name="user" value="${esc(cfg.user)}" placeholder="可选"></div>
<div><label>密码</label><input type="password" name="password" value="${esc(cfg.password)}" placeholder="可选"></div>
</div>
<label>流配置 (Profile)</label>
<input name="profile" value="${esc(cfg.profile)}" placeholder="pass">
<div class="sec">外部源与外部节目单（可选）</div>
<label>外部 M3U 链接</label>
<input name="m3uUrl" value="${esc(cfg.m3uUrl)}" placeholder="https://example.com/live.m3u">
<label>外部 XMLTV EPG 地址（支持 .xml / .xml.gz）</label>
<input name="xmltvUrl" value="${esc(cfg.xmltvUrl)}" placeholder="https://example.com/epg.xml.gz">
<button type="submit" class="primary">保存并发送到电视</button>
</form>

<div class="sec">上传本地 M3U 文件（从手机/电脑上传到电视）</div>
$curUploaded
<div class="upload-box">
  <div class="upload-row">
    <input type="file" id="m3uFile" accept=".m3u,.m3u8,.txt,.gz,audio/x-mpegurl,application/vnd.apple.mpegurl,text/plain">
    <button type="button" class="btn-up" id="upBtn" onclick="uploadM3u()">上传</button>
  </div>
  <div class="msg" id="upMsg">支持 .m3u / .m3u8 / .m3u.gz（上限 12 MB），上传后电视自动加载。</div>
</div>
$remoteHint
</div>
<script>
async function uploadM3u(){
  const inp=document.getElementById('m3uFile'),msg=document.getElementById('upMsg'),btn=document.getElementById('upBtn');
  const f=inp.files&&inp.files[0];
  if(!f){msg.className='msg err';msg.textContent='请先选择一个本地 M3U 文件';return;}
  btn.disabled=true;btn.textContent='上传中…';msg.className='msg';msg.textContent='';
  try{
    const r=await fetch('/api/upload-m3u',{method:'POST',headers:{'X-File-Name':encodeURIComponent(f.name),'Content-Type':'application/octet-stream'},body:f});
    const d=await r.json();
    if(r.ok&&d.ok){
      msg.className='msg';
      msg.textContent='已上传 '+d.filename+'（共 '+d.channels+' 个频道），电视正在自动加载！';
      const b=document.getElementById('curM3u');
      b.style.display='flex';b.querySelector('span').innerHTML='当前已上传：<b>'+d.filename.replace(/</g,'&lt;')+'</b>';
      inp.value='';
    }else{
      msg.className='msg err';msg.textContent=d.error||'上传失败';
    }
  }catch(e){
    msg.className='msg err';msg.textContent='上传失败，请确认手机与电视在同一局域网';
  }finally{
    btn.disabled=false;btn.textContent='上传';
  }
}
async function deleteM3u(){
  if(!confirm('确认清除已上传的本地 M3U 文件吗？')) return;
  try{
    const r=await fetch('/api/delete-m3u',{method:'POST'});
    if(r.ok){
      document.getElementById('curM3u').style.display='none';
      const msg=document.getElementById('upMsg');
      msg.className='msg';msg.textContent='已清除本地 M3U 文件';
    }
  }catch(e){}
}
</script></body></html>"""
    }

    private fun renderSavedPage(): String = """<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>配置已保存</title>
<style>
body{margin:0;background:#0d121a;color:#eef3fa;font-family:-apple-system,system-ui,sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;padding:20px}
.box{max-width:380px;background:#141c28;border:1px solid #243044;border-radius:12px;padding:24px;text-align:center}
h2{margin:0 0 8px;color:#5fa8f5;font-size:18px}
p{margin:0;color:#9eb0c9;font-size:14px;line-height:1.6}
</style></head><body>
<div class="box"><h2>已发送到电视</h2><p>TvH-TV 正在自动加载新配置，你可以直接关闭此页面。</p></div>
</body></html>"""

    companion object {
        fun findLanIpv4(): String? = runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var fallback: String? = null
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (addr.isSiteLocalAddress) {
                            val n = ni.name.lowercase()
                            if (n.startsWith("eth") || n.startsWith("wlan") || n.startsWith("en")) {
                                return@runCatching ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
            }
            fallback
        }.getOrNull()
    }
}
