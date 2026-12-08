package com.veladrop.app.net

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class WebDropSharedFile(
    val id: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val uri: Uri? = null,
    val file: File? = null,
)

@Serializable
data class WebDropFileInfo(
    val id: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
)

@Serializable
data class WebDropAuthRequest(
    val pin: String = "",
)

@Serializable
data class WebDropAuthResponse(
    val ok: Boolean,
    val sessionToken: String = "",
    val deviceName: String = "",
    val sharedFiles: List<WebDropFileInfo> = emptyList(),
    val error: String? = null,
)

@Serializable
data class WebDropFilesResponse(
    val ok: Boolean,
    val files: List<WebDropFileInfo> = emptyList(),
    val error: String? = null,
)

data class WebDropUiState(
    val active: Boolean = false,
    val pin: String = "",
    val expiresAtMs: Long = 0L,
    val sharedFiles: List<WebDropSharedFile> = emptyList(),
)

sealed interface WebDropAuthResult {
    data class Success(val sessionToken: String, val files: List<WebDropFileInfo>) : WebDropAuthResult
    data object Inactive : WebDropAuthResult
    data object RateLimited : WebDropAuthResult
    data object InvalidPin : WebDropAuthResult
}

/**
 * Ephemeral in-memory Offline Web Drop session manager (15-min auto-expiry, fresh 6-digit PIN,
 * single-session token NEVER persisted to paired peers, zero external CDNs).
 */
class WebDropManager {
    private val rng = SecureRandom()
    private val lock = Any()
    private val sharedMap = LinkedHashMap<String, WebDropSharedFile>()
    private val failedAttempts = ConcurrentHashMap<String, MutableList<Long>>()

    @Volatile
    private var active: Boolean = false
    @Volatile
    private var pin: String = ""
    @Volatile
    private var sessionToken: String = ""
    @Volatile
    private var expiresAtMs: Long = 0L

    private val _state = MutableStateFlow(WebDropUiState())
    val state: StateFlow<WebDropUiState> = _state.asStateFlow()

    fun start(nowMs: Long = System.currentTimeMillis()): WebDropUiState = synchronized(lock) {
        val freshPin = String.format(java.util.Locale.US, "%06d", rng.nextInt(1_000_000))
        val tokenBytes = ByteArray(24).also { rng.nextBytes(it) }
        val freshToken = tokenBytes.joinToString("") { "%02x".format(it) }
        active = true
        pin = freshPin
        sessionToken = freshToken
        expiresAtMs = nowMs + SESSION_DURATION_MS
        failedAttempts.clear()
        publishStateLocked()
    }

    fun stop(): WebDropUiState = synchronized(lock) {
        active = false
        pin = ""
        sessionToken = ""
        expiresAtMs = 0L
        sharedMap.clear()
        failedAttempts.clear()
        publishStateLocked()
    }

    fun isActive(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        if (!active) return false
        if (nowMs >= expiresAtMs) {
            active = false
            pin = ""
            sessionToken = ""
            expiresAtMs = 0L
            sharedMap.clear()
            publishStateLocked()
            return false
        }
        true
    }

    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        if (!isActive(nowMs)) 0 else ((expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L).toInt()
    }

    fun authenticatePin(
        remoteKey: String,
        candidatePin: String,
        nowMs: Long = System.currentTimeMillis(),
    ): WebDropAuthResult = synchronized(lock) {
        if (!isActive(nowMs)) return WebDropAuthResult.Inactive
        val key = remoteKey.ifBlank { "unknown" }
        val recent = failedAttempts.computeIfAbsent(key) { mutableListOf() }
        recent.removeAll { nowMs - it > RATE_LIMIT_WINDOW_MS }
        if (recent.size >= MAX_FAILED_ATTEMPTS) {
            return WebDropAuthResult.RateLimited
        }
        val clean = candidatePin.trim()
        val matched = clean.length == 6 &&
            pin.length == 6 &&
            MessageDigest.isEqual(clean.toByteArray(Charsets.US_ASCII), pin.toByteArray(Charsets.US_ASCII))
        if (!matched) {
            recent += nowMs
            return WebDropAuthResult.InvalidPin
        }
        recent.clear()
        WebDropAuthResult.Success(
            sessionToken = sessionToken,
            files = sharedFileInfosLocked(),
        )
    }

    fun validateSessionToken(token: String?, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        if (!isActive(nowMs) || token.isNullOrBlank() || sessionToken.isBlank()) return false
        MessageDigest.isEqual(
            token.trim().toByteArray(Charsets.UTF_8),
            sessionToken.toByteArray(Charsets.UTF_8),
        )
    }

    fun addSharedFile(name: String, mime: String, sizeBytes: Long, uri: Uri? = null, file: File? = null): WebDropSharedFile =
        synchronized(lock) {
            val item = WebDropSharedFile(
                id = UUID.randomUUID().toString().replace("-", "").take(12),
                name = NetworkUtils.sanitizeFilename(name),
                mime = mime.ifBlank { NetworkUtils.guessMimeFromName(name) },
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                uri = uri,
                file = file,
            )
            sharedMap[item.id] = item
            publishStateLocked()
            item
        }

    fun removeSharedFile(id: String) = synchronized(lock) {
        if (sharedMap.remove(id) != null) {
            publishStateLocked()
        }
    }

    fun listSharedFiles(nowMs: Long = System.currentTimeMillis()): List<WebDropFileInfo> = synchronized(lock) {
        if (!isActive(nowMs)) emptyList() else sharedFileInfosLocked()
    }

    fun findSharedFile(id: String, nowMs: Long = System.currentTimeMillis()): WebDropSharedFile? = synchronized(lock) {
        if (!isActive(nowMs)) null else sharedMap[id]
    }

    private fun sharedFileInfosLocked(): List<WebDropFileInfo> =
        sharedMap.values.map { WebDropFileInfo(it.id, it.name, it.mime, it.sizeBytes) }

    private fun publishStateLocked(): WebDropUiState {
        val snap = WebDropUiState(
            active = active,
            pin = pin,
            expiresAtMs = expiresAtMs,
            sharedFiles = sharedMap.values.toList(),
        )
        _state.value = snap
        return snap
    }

    fun renderDropHtml(deviceName: String, nowMs: Long = System.currentTimeMillis()): String {
        val safeName = escapeHtml(deviceName.ifBlank { "Vela" })
        if (!isActive(nowMs)) {
            return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Vela Web Drop</title><style>
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;background:radial-gradient(circle at 50% 0%,rgba(186,230,253,.11),transparent 52%),#05070D;color:#F4FAFF;font:14px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:20px}
.card{width:100%;max-width:380px;padding:28px 24px;border-radius:24px;background:linear-gradient(180deg,#11192B,#090D16);border:1px solid rgba(226,240,255,.16);box-shadow:0 24px 60px rgba(0,0,0,.6);text-align:center}
h1{margin:0 0 8px;font-size:19px;font-weight:600;letter-spacing:-.02em}p{margin:0;color:#8EA4C0;font-size:13px}
</style></head><body><div class="card"><h1>Web Drop Inactive</h1><p>Open Vela on $safeName and tap <strong>Web Drop / QR</strong> to start a local 15-minute session.</p></div></body></html>"""
        }

        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Vela Web Drop · $safeName</title><style>
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;justify-content:center;align-items:flex-start;background:radial-gradient(circle at 50% 0%,rgba(186,230,253,.14),transparent 48%),#05070D;color:#F4FAFF;font:14px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:24px 16px 40px}
.shell{width:100%;max-width:440px;display:flex;flex-direction:column;gap:14px}
.card{border-radius:24px;background:linear-gradient(180deg,#11192B,#090D16);border:1px solid rgba(226,240,255,.18);box-shadow:0 20px 56px rgba(0,0,0,.58);padding:20px}
.head{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:4px}
.title{font-size:19px;font-weight:600;letter-spacing:-.02em;margin:0}
.sub{font-size:12px;color:#8EA4C0;margin:2px 0 0}
.badge{font-size:11px;color:#BAE6FD;background:rgba(147,197,253,.12);border:1px solid rgba(186,230,253,.28);padding:3px 9px;border-radius:99px;white-space:nowrap}
.pin-row{display:flex;gap:8px;margin-top:14px}
input[type=text]{flex:1;background:#070B14;border:1px solid rgba(226,240,255,.16);border-radius:14px;padding:11px 14px;color:#F4FAFF;font-size:16px;letter-spacing:.22em;text-align:center;outline:none}
input[type=text]:focus{border-color:rgba(186,230,253,.6)}
.btn{border:none;border-radius:99px;padding:10px 18px;font-size:13px;font-weight:600;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;text-decoration:none}
.btn-pearl{background:linear-gradient(180deg,#F6FAFF,#E3EFFB);color:#090D16}
.btn-quiet{background:linear-gradient(180deg,#161F33,#101726);color:#F4FAFF;border:1px solid rgba(226,240,255,.18)}
.dropzone{margin-top:12px;border:1px dashed rgba(186,230,253,.35);border-radius:18px;background:#070B14;padding:24px 16px;text-align:center;cursor:pointer;transition:border-color .15s,background .15s}
.dropzone.over{border-color:#BAE6FD;background:#0D1628}
.bar{height:4px;border-radius:99px;background:rgba(255,255,255,.08);overflow:hidden;margin-top:12px;display:none}
.bar>i{display:block;height:100%;width:0;background:linear-gradient(90deg,#7DD3FC,#F4FAFF);transition:width .12s}
.status{margin-top:10px;font-size:12px;color:#8EA4C0;min-height:18px}
.err{color:#F87171}.ok{color:#6EE7B7}
.list{display:flex;flex-direction:column;gap:8px;margin-top:10px}
.row{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 12px;border-radius:14px;background:#0A101D;border:1px solid rgba(226,240,255,.1)}
.meta{min-width:0;flex:1}.fname{font-size:13px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.fsize{font-size:11px;color:#8EA4C0}
.hide{display:none}
</style></head><body><div class="shell">
<div class="card">
  <div class="head"><div><h1 class="title">Vela Web Drop</h1><p class="sub">Local Wi-Fi · $safeName</p></div><span class="badge">Offline LAN</span></div>
  <div id="authBox"><p class="sub" style="margin-top:10px">Enter the 6-digit PIN shown in Vela:</p>
    <div class="pin-row"><input id="pinIn" type="text" inputmode="numeric" maxlength="6" placeholder="000000"><button class="btn btn-pearl" id="unlockBtn">Connect</button></div>
    <div id="authStatus" class="status"></div>
  </div>
  <div id="mainBox" class="hide">
    <div id="dz" class="dropzone"><div style="font-weight:600;margin-bottom:4px">Send files to $safeName</div><div class="sub">Drop files here or tap to browse</div><input id="fileIn" type="file" multiple class="hide"></div>
    <div id="bar" class="bar"><i id="barFill"></i></div>
    <div id="upStatus" class="status"></div>
  </div>
</div>
<div id="dlCard" class="card hide">
  <div class="head"><h2 class="title" style="font-size:15px">Shared from $safeName</h2><button class="btn btn-quiet" id="refBtn" style="padding:6px 12px;font-size:12px">Refresh</button></div>
  <div id="fileList" class="list"></div>
</div>
</div><script>
let tok='';const $=(id)=>document.getElementById(id);
function fmt(b){if(b<1024)return b+' B';if(b<1048576)return (b/1024).toFixed(1)+' KB';return (b/1048576).toFixed(1)+' MB';}
async function auth(pin){
  $('authStatus').className='status';$('authStatus').textContent='Connecting…';
  try{
    const r=await fetch('/drop/auth',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({pin})});
    const j=await r.json();
    if(!r.ok||!j.ok){$('authStatus').className='status err';$('authStatus').textContent=j.error||'Invalid PIN';return;}
    tok=j.sessionToken;$('authBox').classList.add('hide');$('mainBox').classList.remove('hide');$('dlCard').classList.remove('hide');
    renderFiles(j.sharedFiles||[]);
  }catch(e){$('authStatus').className='status err';$('authStatus').textContent='Connection failed';}
}
function renderFiles(files){
  const el=$('fileList');el.innerHTML='';
  if(!files.length){el.innerHTML='<div class="sub">No files staged from device yet.</div>';return;}
  files.forEach(f=>{
    const row=document.createElement('div');row.className='row';
    const meta=document.createElement('div');meta.className='meta';
    meta.innerHTML='<div class="fname"></div><div class="fsize"></div>';
    meta.querySelector('.fname').textContent=f.name;meta.querySelector('.fsize').textContent=fmt(f.sizeBytes);
    const a=document.createElement('a');a.className='btn btn-pearl';a.style.padding='7px 14px';a.style.fontSize='12px';
    a.href='/drop/download/'+encodeURIComponent(f.id)+'?token='+encodeURIComponent(tok);a.textContent='Download';
    row.appendChild(meta);row.appendChild(a);el.appendChild(row);
  });
}
async function refreshFiles(){
  if(!tok)return;
  const r=await fetch('/drop/files',{headers:{'X-Vela-Drop-Token':tok}});
  if(r.ok){const j=await r.json();renderFiles(j.files||[]);}
}
async function uploadFiles(list){
  if(!tok||!list||!list.length)return;
  const bar=$('bar'),fill=$('barFill'),st=$('upStatus');bar.style.display='block';
  for(let i=0;i<list.length;i++){
    const f=list[i];st.className='status';st.textContent='Sending '+f.name+' ('+(i+1)+'/'+list.length+')…';fill.style.width='8%';
    await new Promise((res)=>{
      const xhr=new XMLHttpRequest();xhr.open('POST','/drop/upload');
      xhr.setRequestHeader('X-Vela-Drop-Token',tok);
      xhr.setRequestHeader('X-Vela-File-Name',encodeURIComponent(f.name));
      xhr.setRequestHeader('X-Vela-Mime-Type',f.type||'application/octet-stream');
      xhr.upload.onprogress=(ev)=>{if(ev.lengthComputable)fill.style.width=Math.round((ev.loaded/ev.total)*100)+'%';};
      xhr.onload=()=>{if(xhr.status>=200&&xhr.status<300){fill.style.width='100%';st.className='status ok';st.textContent='Sent '+f.name;}else{st.className='status err';st.textContent='Failed ('+xhr.status+')';}res();};
      xhr.onerror=()=>{st.className='status err';st.textContent='Upload error';res();};
      xhr.send(f);
    });
  }
}
$('unlockBtn').onclick=()=>auth($('pinIn').value.trim());
$('pinIn').onkeydown=(e)=>{if(e.key==='Enter')auth($('pinIn').value.trim());};
$('refBtn').onclick=refreshFiles;
const dz=$('dz'),fi=$('fileIn');
dz.onclick=()=>fi.click();
fi.onchange=()=>uploadFiles(fi.files);
dz.ondragover=(e)=>{e.preventDefault();dz.classList.add('over');};
dz.ondragleave=()=>dz.classList.remove('over');
dz.ondrop=(e)=>{e.preventDefault();dz.classList.remove('over');uploadFiles(e.dataTransfer.files);};
const urlPin=new URLSearchParams(location.search).get('pin');
if(urlPin&&/^\d{6}$/.test(urlPin)){$('pinIn').value=urlPin;auth(urlPin);}
</script></body></html>"""
    }

    private fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        const val SESSION_DURATION_MS = 15L * 60L * 1000L
        private const val RATE_LIMIT_WINDOW_MS = 60_000L
        private const val MAX_FAILED_ATTEMPTS = 10
    }
}
