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
 * Supports Tvheadend, XMLTV, and full multi-M3U management (URLs + local file uploads,
 * per-source enable/disable, priority reordering, grouping mode & duplicate merging).
 */
class LanConfigServer(
    private val currentConfigProvider: () -> ConfigSnapshot,
    private val onApplyConfig: (ConfigSnapshot) -> Unit,
    private val m3uController: M3uWebController,
) {
    data class ConfigSnapshot(
        val address: String,
        val user: String,
        val password: String,
        val profile: String,
        val xmltvUrl: String,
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
                method == "POST" && path == "/save" -> {
                    val len = contentLength.coerceIn(0, 65536)
                    val bodyBytes = readExact(input, len)
                    val form = parseForm(String(bodyBytes, StandardCharsets.UTF_8))
                    val snap = ConfigSnapshot(
                        address = form["address"].orEmpty().trim(),
                        user = form["user"].orEmpty().trim(),
                        password = form["password"].orEmpty(),
                        profile = form["profile"].orEmpty().trim().ifEmpty { "pass" },
                        xmltvUrl = form["xmltvUrl"].orEmpty().trim(),
                    )
                    onApplyConfig(snap)
                    sendHtml(client, renderSavedPage())
                }
                method == "GET" && path == "/api/m3u-sources" -> {
                    sendJson(client, 200, m3uController.getSnapshot().toJson())
                }
                method == "POST" && path == "/api/m3u-sources/add-url" -> {
                    val form = parseForm(String(readExact(input, contentLength.coerceIn(0, 65536)), StandardCharsets.UTF_8))
                    val res = m3uController.addUrls(
                        name = form["name"].orEmpty().trim(),
                        rawUrls = form["url"].orEmpty(),
                    )
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/toggle" -> {
                    val form = parseForm(String(readExact(input, contentLength.coerceIn(0, 8192)), StandardCharsets.UTF_8))
                    val res = m3uController.toggleSource(form["id"].orEmpty().trim())
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/move" -> {
                    val form = parseForm(String(readExact(input, contentLength.coerceIn(0, 8192)), StandardCharsets.UTF_8))
                    val dir = form["dir"]?.toIntOrNull() ?: 0
                    val res = m3uController.moveSource(form["id"].orEmpty().trim(), dir)
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/delete" -> {
                    val form = parseForm(String(readExact(input, contentLength.coerceIn(0, 8192)), StandardCharsets.UTF_8))
                    val res = m3uController.deleteSource(form["id"].orEmpty().trim())
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
                }
                method == "POST" && path == "/api/m3u-sources/settings" -> {
                    val form = parseForm(String(readExact(input, contentLength.coerceIn(0, 8192)), StandardCharsets.UTF_8))
                    val groupMode = form["groupMode"]?.toIntOrNull()
                    val mergeDup = form["mergeDuplicates"]?.let { it == "true" || it == "1" }
                    val res = m3uController.updateSettings(groupMode, mergeDup)
                    sendJson(client, if (res.ok) 200 else 400, res.toJson())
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
        val remoteHint = if (!cfg.webRemoteUrl.isNullOrEmpty()) {
            """<div class="foot">需要手机操控电视？<a href="${esc(cfg.webRemoteUrl)}" target="_blank">打开网页遥控器 (${esc(cfg.webRemoteUrl)})</a></div>"""
        } else ""
        return """<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>TvH-TV 扫码配置</title>
<style>
*{box-sizing:border-box}
body{margin:0;background:#0d121a;color:#eef3fa;font-family:-apple-system,system-ui,sans-serif;padding:18px 14px 32px}
.card{max-width:500px;margin:0 auto 14px;background:#141c28;border:1px solid #243044;border-radius:12px;padding:18px}
h1{font-size:18px;margin:0 0 6px;color:#fff}
h2{font-size:15px;margin:0 0 6px;color:#fff}
p{font-size:12.5px;color:#8fa0b8;margin:0 0 12px;line-height:1.5}
label{display:block;font-size:12px;color:#9eb0c9;margin:10px 0 4px}
input,textarea{width:100%;background:#0b1017;border:1px solid #2b384e;border-radius:8px;color:#fff;padding:9px 11px;font-size:13.5px;font-family:inherit}
textarea{min-height:66px;resize:vertical}
input:focus,textarea:focus{outline:none;border-color:#5fa8f5}
.row{display:flex;gap:10px}.row>div{flex:1}
button.primary{width:100%;margin-top:14px;background:#5fa8f5;color:#0a1320;border:none;border-radius:8px;padding:11px;font-size:14.5px;font-weight:600;cursor:pointer}
.policy{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-bottom:12px}
.pbox{background:#0b1017;border:1px solid #223045;border-radius:9px;padding:8px 10px}
.pbox .pl{font-size:11px;color:#8fa0b8;margin-bottom:6px}
.seg{display:flex;gap:4px}
.seg button{flex:1;background:#141e2c;color:#9eb0c9;border:1px solid #26354c;border-radius:6px;padding:6px 4px;font-size:11.5px;cursor:pointer}
.seg button.on{background:#1f4b7a;border-color:#5fa8f5;color:#fff;font-weight:600}
.src-list{display:flex;flex-direction:column;gap:8px;margin-bottom:14px}
.src-empty{text-align:center;font-size:12.5px;color:#7e93ae;padding:14px;background:#0b1017;border:1px dashed #25344b;border-radius:9px}
.src-item{background:#0b1017;border:1px solid #223045;border-radius:9px;padding:9px 10px;display:flex;align-items:center;gap:8px}
.src-item.off{opacity:.58}
.tag{font-size:10.5px;font-weight:600;padding:2px 6px;border-radius:5px;white-space:nowrap}
.tag.url{background:#153150;color:#7cc0ff}
.tag.file{background:#342a14;color:#e8be5a}
.src-meta{flex:1;min-width:0}
.src-name{font-size:13px;font-weight:600;color:#eef3fa;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.src-sub{font-size:11px;color:#7e93ae;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px}
.ops{display:flex;gap:4px;align-items:center}
.op{background:#152030;color:#c7d8ee;border:1px solid #2a3b55;border-radius:6px;padding:5px 7px;font-size:11.5px;cursor:pointer}
.op.on{background:#19446f;border-color:#5fa8f5;color:#fff}
.op.del{background:#311a21;border-color:#5f2d39;color:#ff9aa8}
.sub-box{background:#0b1017;border:1px solid #223045;border-radius:10px;padding:12px;margin-top:10px}
.sub-title{font-size:12px;color:#6eb5ff;font-weight:600;margin-bottom:6px}
.btn-row{display:flex;gap:8px;align-items:center;margin-top:8px}
.btn-act{white-space:nowrap;background:#224c7a;color:#fff;border:1px solid #4c8fd6;border-radius:8px;padding:9px 14px;font-size:13px;font-weight:600;cursor:pointer}
.btn-act:disabled{opacity:.6}
.msg{margin-top:8px;font-size:12px;color:#7cc0ff;min-height:16px}
.msg.err{color:#ff8b94}
.foot{margin-top:12px;text-align:center;font-size:12px;color:#8fa0b8}
.foot a{color:#6eb5ff;text-decoration:none}
</style></head><body>
<div class="card">
  <h1>TvH-TV 局域网配置</h1>
  <p>可自由组合 Tvheadend 服务器、多个远程 M3U 链接、多份本地上传 M3U 文件与外部 XMLTV 节目单。</p>
  <form method="post" action="/save">
    <label>Tvheadend 服务器地址（可选）</label>
    <input name="address" value="${esc(cfg.address)}" placeholder="192.168.1.100:9981">
    <div class="row">
      <div><label>用户名</label><input name="user" value="${esc(cfg.user)}" placeholder="可选"></div>
      <div><label>密码</label><input type="password" name="password" value="${esc(cfg.password)}" placeholder="可选"></div>
    </div>
    <label>流配置 (Profile)</label>
    <input name="profile" value="${esc(cfg.profile)}" placeholder="pass">
    <label>外部 XMLTV EPG 地址（可选，支持 .xml / .xml.gz）</label>
    <input name="xmltvUrl" value="${esc(cfg.xmltvUrl)}" placeholder="https://example.com/epg.xml.gz">
    <button type="submit" class="primary">保存服务器与节目单</button>
  </form>
</div>

<div class="card">
  <h2>M3U 直播源管理（支持多个）</h2>
  <p>支持分别启用/停用、调整线路优先级（排在前面优先作为主线路）、切换分组融合/来源隔离与同名多线路聚合。</p>
  <div class="policy">
    <div class="pbox">
      <div class="pl">频道分组方式</div>
      <div class="seg">
        <button type="button" id="gm0" onclick="setPolicy(0,null)">按内容融合</button>
        <button type="button" id="gm1" onclick="setPolicy(1,null)">按来源隔离</button>
      </div>
    </div>
    <div class="pbox">
      <div class="pl">同名频道处理</div>
      <div class="seg">
        <button type="button" id="md1" onclick="setPolicy(null,true)">合并多线路</button>
        <button type="button" id="md0" onclick="setPolicy(null,false)">独立显示</button>
      </div>
    </div>
  </div>

  <div class="src-list" id="srcList"><div class="src-empty">正在加载源列表…</div></div>

  <div class="sub-box">
    <div class="sub-title">添加远程 M3U 链接（支持多行批量粘贴）</div>
    <input id="urlName" placeholder="源名称（可选，如：谷豆单播 / 港台备用）" style="margin-bottom:8px">
    <textarea id="urlInput" placeholder="https://example.com/live1.m3u&#10;https://example.com/live2.m3u"></textarea>
    <div class="btn-row">
      <button type="button" class="btn-act" id="addUrlBtn" onclick="addUrls()">添加链接</button>
      <div class="msg" id="urlMsg" style="margin:0"></div>
    </div>
  </div>

  <div class="sub-box">
    <div class="sub-title">上传本地 M3U 文件（可连续上传多份，互不覆盖）</div>
    <input id="fileName" placeholder="源名称（可选，默认使用文件名）" style="margin-bottom:8px">
    <div class="btn-row" style="margin-top:0">
      <input type="file" id="m3uFile" multiple accept=".m3u,.m3u8,.txt,.gz,audio/x-mpegurl,application/vnd.apple.mpegurl,text/plain" style="padding:7px">
      <button type="button" class="btn-act" id="upBtn" onclick="uploadFiles()">上传</button>
    </div>
    <div class="msg" id="upMsg">支持 .m3u / .m3u8 / .m3u.gz（单文件上限 12 MB）。</div>
  </div>
  $remoteHint
</div>

<script>
function esc(s){return (s||'').replace(/[&<>"]/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[m]));}
function renderState(d){
  document.getElementById('gm0').className = d.groupMode===0?'on':'';
  document.getElementById('gm1').className = d.groupMode===1?'on':'';
  document.getElementById('md1').className = d.mergeDuplicates?'on':'';
  document.getElementById('md0').className = !d.mergeDuplicates?'on':'';
  const el=document.getElementById('srcList');
  const list=d.sources||[];
  if(!list.length){
    el.innerHTML='<div class="src-empty">尚未添加 M3U 源，可在下方粘贴链接或上传本地文件</div>';
    return;
  }
  el.innerHTML=list.map((s,i)=>'<div class="src-item'+(s.enabled?'':' off')+'">'+
    '<span class="tag '+(s.type===1?'file':'url')+'">'+(s.type===1?'本地':'链接')+'</span>'+
    '<div class="src-meta"><div class="src-name">'+esc(s.name)+'</div><div class="src-sub">'+esc(s.type===1?s.fileName:s.url)+'</div></div>'+
    '<div class="ops">'+
    '<button type="button" class="op'+(s.enabled?' on':'')+'" onclick="toggleSrc(\''+esc(s.id)+'\')">'+(s.enabled?'启用':'停用')+'</button>'+
    (i>0?'<button type="button" class="op" onclick="moveSrc(\''+esc(s.id)+'\',-1)">↑</button>':'')+
    (i<list.length-1?'<button type="button" class="op" onclick="moveSrc(\''+esc(s.id)+'\',1)">↓</button>':'')+
    '<button type="button" class="op del" onclick="delSrc(\''+esc(s.id)+'\',\''+esc(s.name)+'\')">删</button>'+
    '</div></div>').join('');
}
async function loadSources(){
  try{const r=await fetch('/api/m3u-sources');if(r.ok) renderState(await r.json());}catch(e){}
}
async function postForm(url,obj){
  const body=Object.keys(obj).filter(k=>obj[k]!==null&&obj[k]!==undefined).map(k=>encodeURIComponent(k)+'='+encodeURIComponent(obj[k])).join('&');
  const r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body});
  return {ok:r.ok,data:await r.json()};
}
async function setPolicy(gm,md){
  const res=await postForm('/api/m3u-sources/settings',{groupMode:gm,mergeDuplicates:md});
  if(res.ok&&res.data.ok) renderState(res.data);
}
async function toggleSrc(id){
  const res=await postForm('/api/m3u-sources/toggle',{id});
  if(res.ok&&res.data.ok) renderState(res.data);
}
async function moveSrc(id,dir){
  const res=await postForm('/api/m3u-sources/move',{id,dir});
  if(res.ok&&res.data.ok) renderState(res.data);
}
async function delSrc(id,name){
  if(!confirm('确认删除直播源「'+name+'」吗？')) return;
  const res=await postForm('/api/m3u-sources/delete',{id});
  if(res.ok&&res.data.ok) renderState(res.data);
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
      renderState(res.data);
      document.getElementById('urlName').value='';
      document.getElementById('urlInput').value='';
      msg.className='msg';msg.textContent='已添加 '+(res.data.added||1)+' 个源，电视正在加载';
    }else{
      msg.className='msg err';msg.textContent=res.data.error||'添加失败';
    }
  }catch(e){msg.className='msg err';msg.textContent='网络请求失败';}
  finally{btn.disabled=false;}
}
async function uploadFiles(){
  const inp=document.getElementById('m3uFile'),msg=document.getElementById('upMsg'),btn=document.getElementById('upBtn');
  const customName=document.getElementById('fileName').value.trim();
  const files=inp.files?Array.from(inp.files):[];
  if(!files.length){msg.className='msg err';msg.textContent='请先选择本地 M3U 文件';return;}
  btn.disabled=true;btn.textContent='上传中…';msg.className='msg';
  let okCount=0,totalCh=0,lastErr='';
  try{
    for(const f of files){
      const hdrs={'X-File-Name':encodeURIComponent(f.name),'Content-Type':'application/octet-stream'};
      if(customName && files.length===1) hdrs['X-Source-Name']=encodeURIComponent(customName);
      const r=await fetch('/api/upload-m3u',{method:'POST',headers:hdrs,body:f});
      const d=await r.json();
      if(r.ok&&d.ok){okCount++;totalCh+=(d.channels||0);}
      else{lastErr=d.error||'上传失败';}
    }
    if(okCount>0){
      msg.className='msg';
      msg.textContent='已上传 '+okCount+' 份文件（共 '+totalCh+' 个频道）'+(lastErr?('，部分失败：'+lastErr):'，电视正在加载！');
      inp.value='';document.getElementById('fileName').value='';
      await loadSources();
    }else{
      msg.className='msg err';msg.textContent=lastErr||'上传失败';
    }
  }catch(e){
    msg.className='msg err';msg.textContent='上传失败，请确认手机与电视在同一局域网';
  }finally{
    btn.disabled=false;btn.textContent='上传';
  }
}
loadSources();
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
p{margin:0 0 14px;color:#9eb0c9;font-size:14px;line-height:1.6}
a{display:inline-block;background:#1e4a7a;color:#fff;text-decoration:none;padding:8px 16px;border-radius:8px;font-size:13px}
</style></head><body>
<div class="box"><h2>已发送到电视</h2><p>TvH-TV 正在自动加载新配置。</p><a href="/">返回配置页</a></div>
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
