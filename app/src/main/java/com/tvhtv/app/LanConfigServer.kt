package com.tvhtv.app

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
 * Starts ONLY while the Connect/Setup card is visible and stops immediately on close.
 */
class LanConfigServer(
    private val currentConfigProvider: () -> ConfigSnapshot,
    private val onApplyConfig: (ConfigSnapshot) -> Unit,
) {
    data class ConfigSnapshot(
        val address: String,
        val user: String,
        val password: String,
        val profile: String,
        val m3uUrl: String,
        val xmltvUrl: String,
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
            client.soTimeout = 5000
            val input = BufferedInputStream(client.getInputStream())
            val reqLine = readLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')

            var contentLength = 0
            while (true) {
                val hdr = readLine(input) ?: break
                if (hdr.isEmpty()) break
                val colon = hdr.indexOf(':')
                if (colon > 0) {
                    val key = hdr.substring(0, colon).trim().lowercase()
                    if (key == "content-length") {
                        contentLength = hdr.substring(colon + 1).trim().toIntOrNull()?.coerceIn(0, 65536) ?: 0
                    }
                }
            }

            if (method == "POST" && path == "/save") {
                val bodyBytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(bodyBytes, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                val form = parseForm(String(bodyBytes, 0, read, StandardCharsets.UTF_8))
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
            } else {
                sendHtml(client, renderFormPage(currentConfigProvider()))
            }
        } catch (_: Exception) {
            // Ignore transient client disconnect
        } finally {
            runCatching { client.close() }
        }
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
        val body = html.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=UTF-8\r\n")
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

    private fun renderFormPage(cfg: ConfigSnapshot): String = """<!doctype html>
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
.sec{font-size:12px;color:#5fa8f5;margin:18px 0 4px;padding-top:12px;border-top:1px solid #222e40;font-weight:600}
button{width:100%;margin-top:18px;background:#5fa8f5;color:#0a1320;border:none;border-radius:8px;padding:12px;font-size:15px;font-weight:600;cursor:pointer}
</style></head><body>
<div class="card">
<h1>TvH-TV 局域网配置</h1>
<p>可只填 Tvheadend、只填外部 M3U，或两者同时填写（支持外部 XMLTV 补全节目单）。</p>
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
<label>外部 M3U 地址</label>
<input name="m3uUrl" value="${esc(cfg.m3uUrl)}" placeholder="https://example.com/live.m3u">
<label>外部 XMLTV EPG 地址（支持 .xml / .xml.gz）</label>
<input name="xmltvUrl" value="${esc(cfg.xmltvUrl)}" placeholder="https://example.com/epg.xml.gz">
<button type="submit">保存并发送到电视</button>
</form></div></body></html>"""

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
