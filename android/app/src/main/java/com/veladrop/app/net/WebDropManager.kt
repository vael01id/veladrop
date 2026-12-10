package com.veladrop.app.net

import android.net.Uri
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class WebDropSharedFile(
    val id: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val uri: Uri? = null,
    val file: File? = null,
)

data class ZipStreamSource(
    val name: String,
    val openStream: () -> InputStream?,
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

@Serializable
data class WebDropClipboardRequest(
    val text: String = "",
)

@Serializable
data class WebDropClipboardResponse(
    val ok: Boolean,
    val length: Int = 0,
    val error: String? = null,
)

sealed interface WebDropClipboardValidation {
    data class Valid(val text: String, val byteLength: Int) : WebDropClipboardValidation
    data object Empty : WebDropClipboardValidation
    data object TooLarge : WebDropClipboardValidation
}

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
    private val clipboardRequests = ConcurrentHashMap<String, MutableList<Long>>()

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
        val freshPin = String.format(Locale.US, "%06d", rng.nextInt(1_000_000))
        val tokenBytes = ByteArray(24).also { rng.nextBytes(it) }
        val freshToken = tokenBytes.joinToString("") { "%02x".format(it) }
        active = true
        pin = freshPin
        sessionToken = freshToken
        expiresAtMs = nowMs + SESSION_DURATION_MS
        failedAttempts.clear()
        clipboardRequests.clear()
        publishStateLocked()
    }

    fun stop(): WebDropUiState = synchronized(lock) {
        active = false
        pin = ""
        sessionToken = ""
        expiresAtMs = 0L
        sharedMap.clear()
        failedAttempts.clear()
        clipboardRequests.clear()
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
            clipboardRequests.clear()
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

    fun allowClipboardRequest(
        remoteKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        if (!isActive(nowMs)) return false
        val key = remoteKey.ifBlank { "unknown" }
        val recent = clipboardRequests.computeIfAbsent(key) { mutableListOf() }
        recent.removeAll { nowMs - it > CLIPBOARD_RATE_WINDOW_MS }
        if (recent.size >= MAX_CLIPBOARD_REQUESTS_PER_WINDOW) {
            return false
        }
        recent += nowMs
        true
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

    fun snapshotSharedFiles(nowMs: Long = System.currentTimeMillis()): List<WebDropSharedFile> = synchronized(lock) {
        if (!isActive(nowMs)) emptyList() else sharedMap.values.toList()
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
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0B0D12;color:#F5F7FA;font:14px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:20px}
.card{width:100%;max-width:380px;padding:28px 24px;border-radius:18px;background:#14171E;border:1px solid rgba(255,255,255,.09);box-shadow:0 24px 60px rgba(0,0,0,.6);text-align:center}
h1{margin:0 0 8px;font-size:19px;font-weight:600;letter-spacing:-.02em}p{margin:0;color:#8B95A5;font-size:13px}
</style></head><body><div class="card"><h1>Web Drop Inactive</h1><p>Open Vela on $safeName and tap <strong>Web Drop / QR</strong> to start a local 15-minute session.</p></div></body></html>"""
        }

        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Vela Web Drop · $safeName</title><style>
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;justify-content:center;align-items:flex-start;background:#0B0D12;color:#F5F7FA;font:14px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:24px 16px 44px}
.shell{width:100%;max-width:448px;display:flex;flex-direction:column;gap:14px}
.card{border-radius:18px;background:#14171E;border:1px solid rgba(255,255,255,.09);box-shadow:0 20px 56px rgba(0,0,0,.58);padding:20px}
.head{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:4px}
.head-actions{display:flex;align-items:center;gap:8px}
.title{font-size:19px;font-weight:600;letter-spacing:-.02em;margin:0}
.sec-title{font-size:15px;font-weight:600;letter-spacing:-.01em;margin:0}
.sub{font-size:12px;color:#8B95A5;margin:2px 0 0}
.badge{font-size:11px;color:#D6DDE8;background:#232936;border:1px solid rgba(255,255,255,.12);padding:3px 9px;border-radius:99px;white-space:nowrap}
.pin-row{display:flex;gap:8px;margin-top:14px}
input[type=text]{flex:1;background:#101319;border:1px solid #232836;border-radius:12px;padding:11px 14px;color:#F5F7FA;font-size:16px;letter-spacing:.22em;text-align:center;outline:none}
input[type=text]:focus,textarea:focus{border-color:rgba(245,247,250,.55)}
textarea{width:100%;min-height:78px;resize:vertical;background:#101319;border:1px solid #232836;border-radius:12px;padding:10px 12px;color:#F5F7FA;font:13px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;outline:none;margin-top:10px}
.btn{border:none;border-radius:10px;padding:10px 16px;font-size:13px;font-weight:600;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;text-decoration:none;transition:opacity .15s}
.btn:disabled{opacity:.45;cursor:default}
.btn-sm{padding:6px 12px;font-size:12px;border-radius:9px}
.btn-pearl{background:#F5F7FA;color:#14171E}
.btn-quiet{background:#242A38;color:#F5F7FA;border:1px solid rgba(255,255,255,.1)}
.dropzone{margin-top:12px;border:1px dashed rgba(255,255,255,.18);border-radius:14px;background:#101319;padding:24px 16px;text-align:center;cursor:pointer;transition:border-color .15s,background .15s}
.dropzone.over{border-color:#F5F7FA;background:#1A1E28}
.prog-wrap{display:none;align-items:center;gap:10px;margin-top:12px}
.prog-wrap.show{display:flex}
.bar{flex:1;height:4px;border-radius:99px;background:rgba(255,255,255,.08);overflow:hidden}
.bar>i{display:block;height:100%;width:0;background:linear-gradient(90deg,#CBD5E1,#F5F7FA);transition:width .12s}
.bar.indet>i{width:38%;animation:slide 1.1s infinite ease-in-out}
@keyframes slide{0%{transform:translateX(-110%)}100%{transform:translateX(290%)}}
.status{margin-top:8px;font-size:12px;color:#8B95A5;min-height:18px}
.err{color:#E57373}.ok{color:#D6DDE8}
.clip-foot{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-top:10px}
.list{display:flex;flex-direction:column;gap:8px;margin-top:10px}
.row{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 12px;border-radius:12px;background:#1A1E28;border:1px solid #232836}
.meta{min-width:0;flex:1}.fname{font-size:13px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.fsize{font-size:11px;color:#8B95A5}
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
    <div id="upProg" class="prog-wrap"><div id="bar" class="bar"><i id="barFill"></i></div><button class="btn btn-quiet btn-sm" id="upCancelBtn" type="button">Cancel</button></div>
    <div id="upStatus" class="status"></div>
  </div>
</div>
<div id="clipCard" class="card hide">
  <div class="head"><div><h2 class="sec-title">Clipboard &amp; Link Beam</h2><p class="sub">Send text or a URL directly to $safeName clipboard</p></div></div>
  <textarea id="clipIn" placeholder="Paste text or link..."></textarea>
  <div class="clip-foot"><div id="clipStatus" class="status" style="margin-top:0"></div><button class="btn btn-pearl btn-sm" id="clipBtn" type="button">Send to Clipboard</button></div>
</div>
<div id="dlCard" class="card hide">
  <div class="head"><h2 class="sec-title">Shared from $safeName</h2><div class="head-actions"><button class="btn btn-pearl btn-sm hide" id="dlAllBtn" type="button">Download All (.zip)</button><button class="btn btn-quiet btn-sm" id="refBtn" type="button">Refresh</button></div></div>
  <div id="dlProg" class="prog-wrap"><div id="dlBar" class="bar"><i id="dlFill"></i></div><button class="btn btn-quiet btn-sm" id="dlCancelBtn" type="button">Cancel</button></div>
  <div id="dlStatus" class="status"></div>
  <div id="fileList" class="list"></div>
</div>
</div><script>
let tok='';let activeXhr=null;let uploadCancelled=false;let activeDlCtrl=null;
const $=(id)=>document.getElementById(id);
function fmt(b){if(b<1024)return b+' B';if(b<1048576)return (b/1024).toFixed(1)+' KB';return (b/1048576).toFixed(1)+' MB';}
async function auth(pin){
  $('authStatus').className='status';$('authStatus').textContent='Connecting...';
  try{
    const r=await fetch('/drop/auth',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({pin})});
    const j=await r.json();
    if(!r.ok||!j.ok){$('authStatus').className='status err';$('authStatus').textContent=j.error||'Invalid PIN';return;}
    tok=j.sessionToken;
    $('authBox').classList.add('hide');$('mainBox').classList.remove('hide');$('clipCard').classList.remove('hide');$('dlCard').classList.remove('hide');
    renderFiles(j.sharedFiles||[]);
    startAutoSync();
  }catch(e){$('authStatus').className='status err';$('authStatus').textContent='Connection failed';}
}
let lastFilesSig=null,syncTimer=null,syncBusy=false;
function filesSig(list){return (list||[]).map(f=>f.id+':'+(f.sizeBytes||0)).join('|');}
function stopAutoSync(){if(syncTimer){clearInterval(syncTimer);syncTimer=null;}}
function startAutoSync(){stopAutoSync();syncTimer=setInterval(()=>{refreshFiles(true);},2000);}
function renderFiles(files){
  const list=Array.isArray(files)?files:[];
  lastFilesSig=filesSig(list);
  const el=$('fileList');el.textContent='';
  const allBtn=$('dlAllBtn');
  if(!list.length){
    allBtn.classList.add('hide');
    const empty=document.createElement('div');empty.className='sub';empty.textContent='No files staged from device yet.';el.appendChild(empty);
    return;
  }
  allBtn.classList.remove('hide');
  list.forEach(f=>{
    const row=document.createElement('div');row.className='row';
    const meta=document.createElement('div');meta.className='meta';
    const fn=document.createElement('div');fn.className='fname';fn.textContent=f.name;
    const fs=document.createElement('div');fs.className='fsize';fs.textContent=fmt(f.sizeBytes);
    meta.appendChild(fn);meta.appendChild(fs);
    const btn=document.createElement('button');btn.type='button';btn.className='btn btn-pearl btn-sm';btn.textContent='Download';
    btn.onclick=()=>downloadWithAbort('/drop/download/'+encodeURIComponent(f.id),f.name,f.sizeBytes);
    row.appendChild(meta);row.appendChild(btn);el.appendChild(row);
  });
}
async function refreshFiles(silent){
  if(!tok||syncBusy)return;
  if(silent&&(document.visibilityState!=='visible'||activeDlCtrl))return;
  syncBusy=true;
  try{
    const r=await fetch('/drop/files',{headers:{'X-Vela-Drop-Session':tok,'X-Vela-Drop-Token':tok}});
    if(r.status===401||r.status===403){stopAutoSync();return;}
    if(r.ok){
      const j=await r.json();
      const next=j.files||[];
      if(!silent||filesSig(next)!==lastFilesSig)renderFiles(next);
    }
  }catch(_){}finally{syncBusy=false;}
}
async function sendClipboard(){
  if(!tok)return;
  const ta=$('clipIn'),st=$('clipStatus'),btn=$('clipBtn');
  const text=ta.value;
  if(!text.trim()){st.className='status err';st.textContent='Enter text or a link first';return;}
  if(new TextEncoder().encode(text).length>65536){st.className='status err';st.textContent='Text exceeds 64 KB limit';return;}
  btn.disabled=true;st.className='status';st.textContent='Sending...';
  try{
    const r=await fetch('/drop/clipboard',{method:'POST',headers:{'Content-Type':'application/json','X-Vela-Drop-Session':tok,'X-Vela-Drop-Token':tok},body:JSON.stringify({text})});
    const j=await r.json().catch(()=>({}));
    if(r.ok&&j.ok){
      st.className='status ok';st.textContent='Sent to clipboard ('+(j.length||text.length)+' chars)';ta.value='';
    }else if(r.status===429){
      st.className='status err';st.textContent='Rate limited, please wait a moment';
    }else if(r.status===413){
      st.className='status err';st.textContent='Text exceeds 64 KB limit';
    }else{
      st.className='status err';st.textContent=j.error||('Failed ('+r.status+')');
    }
  }catch(e){st.className='status err';st.textContent='Clipboard beam failed';}
  finally{btn.disabled=false;}
}
async function downloadWithAbort(url,fallbackName,expectedSize){
  if(!tok)return;
  if(activeDlCtrl){activeDlCtrl.abort();}
  const ctrl=new AbortController();activeDlCtrl=ctrl;
  const prog=$('dlProg'),bar=$('dlBar'),fill=$('dlFill'),st=$('dlStatus');
  prog.classList.add('show');bar.classList.remove('indet');fill.style.width='4%';
  st.className='status';st.textContent='Downloading '+fallbackName+'...';
  try{
    const res=await fetch(url,{headers:{'X-Vela-Drop-Session':tok,'X-Vela-Drop-Token':tok},signal:ctrl.signal});
    if(!res.ok){st.className='status err';st.textContent='Download failed ('+res.status+')';return;}
    const lenHdr=parseInt(res.headers.get('Content-Length')||'0',10);
    const total=lenHdr>0?lenHdr:(expectedSize||0);
    if(!total)bar.classList.add('indet');
    const chunks=[];let received=0;
    const reader=res.body&&res.body.getReader?res.body.getReader():null;
    if(reader){
      while(true){
        const part=await reader.read();
        if(part.done)break;
        chunks.push(part.value);received+=part.value.byteLength;
        if(total>0){
          const pct=Math.min(100,Math.round((received/total)*100));
          fill.style.width=pct+'%';
          st.textContent='Downloading '+fallbackName+' · '+pct+'%';
        }else{
          st.textContent='Downloading '+fallbackName+' · '+fmt(received);
        }
      }
    }else{
      const ab=await res.arrayBuffer();chunks.push(ab);received=ab.byteLength;
    }
    const blob=new Blob(chunks,{type:res.headers.get('Content-Type')||'application/octet-stream'});
    const objUrl=URL.createObjectURL(blob);
    const a=document.createElement('a');a.href=objUrl;a.download=fallbackName;document.body.appendChild(a);a.click();a.remove();
    setTimeout(()=>URL.revokeObjectURL(objUrl),4000);
    bar.classList.remove('indet');fill.style.width='100%';
    st.className='status ok';st.textContent='Downloaded '+fallbackName+' ('+fmt(received)+')';
  }catch(e){
    if(e&&e.name==='AbortError'){st.className='status';st.textContent='Download cancelled';}
    else{st.className='status err';st.textContent='Download failed';}
  }finally{
    if(activeDlCtrl===ctrl)activeDlCtrl=null;
    prog.classList.remove('show');bar.classList.remove('indet');
  }
}
async function uploadFiles(list){
  if(!tok||!list||!list.length)return;
  uploadCancelled=false;
  const prog=$('upProg'),fill=$('barFill'),st=$('upStatus');prog.classList.add('show');
  for(let i=0;i<list.length;i++){
    if(uploadCancelled)break;
    const f=list[i];st.className='status';st.textContent='Sending '+f.name+' ('+(i+1)+'/'+list.length+')...';fill.style.width='6%';
    await new Promise((res)=>{
      const xhr=new XMLHttpRequest();activeXhr=xhr;
      xhr.open('POST','/drop/upload');
      xhr.setRequestHeader('X-Vela-Drop-Session',tok);
      xhr.setRequestHeader('X-Vela-Drop-Token',tok);
      xhr.setRequestHeader('X-Vela-File-Name',encodeURIComponent(f.name));
      xhr.setRequestHeader('X-Vela-Mime-Type',f.type||'application/octet-stream');
      xhr.upload.onprogress=(ev)=>{if(ev.lengthComputable){const p=Math.round((ev.loaded/ev.total)*100);fill.style.width=p+'%';st.textContent='Sending '+f.name+' · '+p+'%';}};
      xhr.onload=()=>{activeXhr=null;if(xhr.status>=200&&xhr.status<300){fill.style.width='100%';st.className='status ok';st.textContent='Sent '+f.name;}else{st.className='status err';st.textContent='Failed ('+xhr.status+')';}res();};
      xhr.onabort=()=>{activeXhr=null;st.className='status';st.textContent='Upload cancelled';res();};
      xhr.onerror=()=>{activeXhr=null;st.className='status err';st.textContent='Upload error';res();};
      xhr.send(f);
    });
  }
  prog.classList.remove('show');
  $('fileIn').value='';
}
$('unlockBtn').onclick=()=>auth($('pinIn').value.trim());
$('pinIn').onkeydown=(e)=>{if(e.key==='Enter')auth($('pinIn').value.trim());};
$('clipBtn').onclick=sendClipboard;
$('clipIn').onkeydown=(e)=>{if((e.ctrlKey||e.metaKey)&&e.key==='Enter')sendClipboard();};
$('refBtn').onclick=()=>refreshFiles(false);
document.addEventListener('visibilitychange',()=>{if(document.visibilityState==='visible')refreshFiles(true);});
$('dlAllBtn').onclick=()=>downloadWithAbort('/drop/download-all','vela-drop.zip',0);
$('dlCancelBtn').onclick=()=>{if(activeDlCtrl)activeDlCtrl.abort();};
$('upCancelBtn').onclick=()=>{uploadCancelled=true;if(activeXhr)activeXhr.abort();};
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
        const val MAX_CLIPBOARD_BYTES = ProtocolConstants.MAX_WEB_DROP_CLIPBOARD_BYTES
        const val MAX_CLIPBOARD_BODY_BYTES = 128 * 1024L
        const val MAX_CLIPBOARD_REQUESTS_PER_WINDOW = 15
        const val CLIPBOARD_RATE_WINDOW_MS = 60_000L
        private const val RATE_LIMIT_WINDOW_MS = 60_000L
        private const val MAX_FAILED_ATTEMPTS = 10
        private const val ZIP_BUFFER_BYTES = 65_536

        fun validateClipboardText(rawText: String?): WebDropClipboardValidation {
            val text = rawText ?: return WebDropClipboardValidation.Empty
            if (text.trim().isEmpty()) return WebDropClipboardValidation.Empty
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_CLIPBOARD_BYTES) return WebDropClipboardValidation.TooLarge
            return WebDropClipboardValidation.Valid(text = text, byteLength = bytes.size)
        }

        fun sanitizeZipEntryName(rawName: String): String {
            val leaf = rawName.replace('\\', '/').substringAfterLast('/').trim()
            val cleaned = leaf.replace(Regex("[\\u0000-\\u001F\\u007F]"), "_")
                .trimStart('.')
                .trim()
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "file" else cleaned
        }

        fun deduplicateZipEntryName(rawName: String, usedLowerNames: MutableSet<String>): String {
            val baseSafe = sanitizeZipEntryName(rawName)
            val initialKey = baseSafe.lowercase(Locale.ROOT)
            if (usedLowerNames.add(initialKey)) {
                return baseSafe
            }
            val dotIdx = baseSafe.lastIndexOf('.')
            val hasExt = dotIdx > 0 && dotIdx < baseSafe.length - 1
            val stem = if (hasExt) baseSafe.substring(0, dotIdx) else baseSafe
            val ext = if (hasExt) baseSafe.substring(dotIdx) else ""
            var suffix = 2
            while (true) {
                val candidate = "$stem ($suffix)$ext"
                if (usedLowerNames.add(candidate.lowercase(Locale.ROOT))) {
                    return candidate
                }
                suffix++
            }
        }

        fun streamZipEntries(sources: List<ZipStreamSource>, output: OutputStream): Int {
            val usedNames = HashSet<String>()
            val buffered = BufferedOutputStream(output, ZIP_BUFFER_BYTES)
            val zos = ZipOutputStream(buffered)
            zos.setMethod(ZipOutputStream.DEFLATED)
            zos.setLevel(Deflater.BEST_SPEED)
            val buf = ByteArray(ZIP_BUFFER_BYTES)
            var writtenCount = 0

            for (src in sources) {
                val input = runCatching { src.openStream() }.getOrNull() ?: continue
                input.use { stream ->
                    val entryName = deduplicateZipEntryName(src.name, usedNames)
                    zos.putNextEntry(ZipEntry(entryName))
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                    }
                    zos.closeEntry()
                    writtenCount++
                }
            }
            zos.finish()
            zos.flush()
            buffered.flush()
            return writtenCount
        }
    }
}
