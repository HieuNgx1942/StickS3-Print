#include "web_server.h"
#include "storage.h"
#include "font_manager.h"
#include "voice_recorder.h"
#include <WiFi.h>
#include <WebServer.h>
#include <DNSServer.h>
#include <ESPmDNS.h>
#include <algorithm>

namespace WebPortal {

static const char* AP_SSID = "M5StickS3-Reader";
static const char* AP_PASS = "12345678";
static constexpr uint8_t  DNS_PORT        = 53;
static constexpr uint32_t WIFI_TIMEOUT_MS = 12000;

static WebServer g_server(80);
static DNSServer g_dns;
static LinkMode  g_mode           = LINK_OFF;
static bool      g_routesAdded    = false;
static bool      g_mdnsStarted    = false;
static uint32_t  g_lastActivityMs = 0;

static OpenDocCallback      g_openCb      = nullptr;
static DisplayCallback      g_displayCb   = nullptr;
static RemoteRecordCallback g_remoteRecCb = nullptr;

void touchActivity() {
  g_lastActivityMs = millis();
}

static String jsonEscape(const String& in) {
  String out;
  out.reserve(in.length() + 16);
  for (size_t i = 0; i < in.length(); i++) {
    char c = in[i];
    if (c == '\\') out += "\\\\";
    else if (c == '"') out += "\\\"";
    else if (c == '\n') out += "\\n";
    else if (c == '\r') continue;
    else if (c == '\t') out += "\\t";
    else if ((uint8_t)c < 0x20) continue;
    else out += c;
  }
  return out;
}

static void drawConnectUi(M5Canvas& cv, const ThemeColors& th,
                          const char* header, const char* line1, const char* line2,
                          const char* hint, int pct) {
  int w = cv.width();
  int h = cv.height();
  cv.fillSprite(th.bg);
  cv.fillRect(0, 0, w, 18, th.statusBg);
  cv.drawFastHLine(0, 0, w, th.glassSheen);
  cv.drawFastHLine(0, 17, w, th.rule);
  FontMgr::drawUtf8Px(cv, header, 8, 13, th.accent, 10);

  int cardX = 8, cardY = 24, cardW = w - 16, cardH = h - 42;
  cv.fillRoundRect(cardX, cardY, cardW, cardH, 8, th.glassCard);
  cv.drawRoundRect(cardX, cardY, cardW, cardH, 8, th.menuBorder);
  cv.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int cy = cardY + cardH / 2 - (pct >= 0 ? 10 : 4);
  int w1 = FontMgr::measureUtf8Px(line1, 13);
  FontMgr::drawUtf8Px(cv, line1, std::max<int>(cardX + 6, (w - w1) / 2), cy, th.bold, 13);
  if (line2 && line2[0]) {
    int w2 = FontMgr::measureUtf8Px(line2, 11);
    FontMgr::drawUtf8Px(cv, line2, std::max<int>(cardX + 6, (w - w2) / 2), cy + 16, th.math, 11);
  }
  if (pct >= 0) {
    int bx = cardX + 12, bw = cardW - 24, by = cardY + cardH - 16;
    cv.fillRoundRect(bx, by, bw, 7, 3, th.scrollTrack);
    cv.drawRoundRect(bx, by, bw, 7, 3, th.menuBorder);
    int fw = (bw * std::clamp<int>(pct, 0, 100)) / 100;
    if (fw > 2) cv.fillRoundRect(bx, by, fw, 7, 3, th.accent);
  }
  if (hint && hint[0]) {
    int wh = FontMgr::measureUtf8Px(hint, 10);
    FontMgr::drawUtf8Px(cv, hint, std::max<int>(4, (w - wh) / 2), h - 5, th.statusFg, 10);
  }
  cv.pushSprite(0, 0);
}

static const char INDEX_HTML[] PROGMEM = R"HTML(<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>M5StickS3 Phone Brain</title>
<style>
  :root{--bg:#060a13;--card:rgba(19,30,49,.78);--fg:#f2f6fc;--muted:#8fa3be;--acc:#5cc8ff;--ok:#22c55e;--warn:#f59e0b;--err:#ef4444;--bd:rgba(255,255,255,.14)}
  *{box-sizing:border-box}
  body{margin:0;padding:14px;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:linear-gradient(155deg,#060a13 0%,#0d1628 50%,#09101e 100%) fixed;color:var(--fg);max-width:760px;margin:auto}
  h1{font-size:1.15rem;margin:0 0 2px;color:var(--acc);letter-spacing:-.01em}
  h2{font-size:.95rem;margin:0 0 6px;color:var(--fg)}
  .sub{font-size:.78rem;color:var(--muted);margin-bottom:8px;line-height:1.4}
  .card{background:var(--card);backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);border:1px solid var(--bd);border-radius:16px;padding:14px;margin-bottom:12px}
  .row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
  .badge{font-size:.72rem;padding:4px 9px;border-radius:999px;background:rgba(15,23,42,.7);border:1px solid var(--bd);color:var(--ok)}
  .meter{height:6px;background:rgba(255,255,255,.08);border-radius:99px;overflow:hidden;margin-top:6px}
  .meter>div{height:100%;background:var(--acc);width:0%;transition:width .2s}
  input[type=text],input[type=password],textarea{width:100%;background:rgba(8,13,22,.8);color:var(--fg);border:1px solid var(--bd);border-radius:10px;padding:9px 11px;font-size:.9rem;font-family:inherit}
  textarea{min-height:110px;font-family:ui-monospace,Consolas,monospace;font-size:.85rem;line-height:1.45;resize:vertical}
  button,.btn{background:var(--acc);color:#041c2c;border:1px solid rgba(255,255,255,.16);border-radius:10px;padding:8px 12px;font-weight:600;font-size:.84rem;cursor:pointer}
  button.sec{background:rgba(255,255,255,.08);color:var(--fg);font-weight:500}
  button.ok{background:var(--ok);color:#042410}
  button.warn{background:var(--warn);color:#2b1800}
  button.del{background:var(--err);color:#fff}
  button.sm{padding:5px 8px;font-size:.75rem;background:rgba(8,13,22,.7);color:#fde68a;border:1px solid var(--bd);font-weight:500}
  audio{width:100%;height:34px;margin-top:8px}
  .docs{display:flex;flex-direction:column;gap:6px;margin-top:8px}
  .doc-item{display:flex;justify-content:space-between;align-items:center;gap:6px;background:rgba(8,13,22,.7);border:1px solid var(--bd);padding:8px 10px;border-radius:10px}
  .doc-name{font-size:.86rem;word-break:break-all;flex:1}
  .doc-sz{font-size:.73rem;color:var(--muted);white-space:nowrap}
  .msg{font-size:.8rem;margin-top:6px;min-height:1.1em;color:var(--muted)}
</style>
</head>
<body>
<div class="row" style="justify-content:space-between;margin-bottom:10px">
  <div>
    <h1>StickS3 Portal</h1>
    <div class="sub" style="margin:0">Cổng Wi-Fi dự phòng</div>
  </div>
  <span id="connBadge" class="badge">Đang nối...</span>
</div>

<div class="card">
  <div class="row" style="justify-content:space-between;margin-bottom:8px">
    <h2 style="margin:0">Giọng nói &amp; Tra nhanh</h2>
    <label style="font-size:.76rem;color:var(--muted);display:flex;align-items:center;gap:5px">
      <input id="autoWhisper" type="checkbox"> Tự dịch Whisper
    </label>
  </div>
  <div class="row">
    <button class="ok" style="flex:1;min-width:150px" onclick="triggerMic()">Thu âm S3</button>
    <button class="sec" onclick="checkVoiceNow()">Tải clip</button>
  </div>
  <div id="voiceInfo" class="msg">Chờ thu âm...</div>
  <audio id="player" controls style="display:none"></audio>
  <div id="whisperBox" style="display:none;margin-top:6px">
    <div id="whisperTxt" class="sub" style="margin:0">Đang tải Whisper...</div>
    <div class="meter"><div id="whisperBar"></div></div>
  </div>
  <div class="row" style="margin-top:10px">
    <input id="queryBox" type="text" placeholder="Câu hỏi..." style="flex:1;min-width:180px">
  </div>
  <div class="row" style="margin-top:7px">
    <button onclick="searchWikiAndPush()">Wiki</button>
    <button class="warn" onclick="copyAndOpenGemini()">Gemini Web</button>
  </div>
  <div id="brainStatus" class="msg"></div>
  <hr style="border:none;border-top:1px solid var(--bd);margin:12px 0">
  <h2>Gửi nhanh</h2>
  <input id="pushTitle" type="text" placeholder="Tiêu đề" style="margin-bottom:6px">
  <textarea id="pushText" placeholder="Văn bản hoặc LaTeX..."></textarea>
  <div class="row" style="margin-top:8px;justify-content:space-between">
    <label style="font-size:.8rem;display:flex;align-items:center;gap:5px">
      <input id="pushSave" type="checkbox"> Lưu Flash
    </label>
    <button class="ok" onclick="pushDisplay()">Gửi S3</button>
  </div>
  <div id="pushStatus" class="msg"></div>
</div>

<div class="card">
  <h2>Hotspot</h2>
  <div class="row" style="margin-bottom:7px">
    <input id="staSsid" type="text" placeholder="Tên Wi-Fi" style="flex:1;min-width:140px">
    <input id="staPass" type="password" placeholder="Mật khẩu" style="flex:1;min-width:140px">
    <button class="ok" onclick="saveSta()">Lưu</button>
  </div>
  <div id="staStatus" class="msg"></div>
</div>

<div class="card">
  <div class="row" style="justify-content:space-between">
    <h2 style="margin:0">Tài liệu</h2>
    <span id="flashInfo" class="sub" style="margin:0">...</span>
  </div>
  <div class="meter"><div id="flashBar"></div></div>
  <div id="docList" class="docs"></div>
  <hr style="border:none;border-top:1px solid var(--bd);margin:12px 0">
  <div class="row" style="margin-bottom:7px">
    <input id="docName" type="text" placeholder="Tên tệp (vd: note.md)" style="flex:1;min-width:150px">
    <label class="btn sec" style="display:inline-block">Mở tệp<input id="filePick" type="file" accept=".md,.txt,text/plain,text/markdown" style="display:none"></label>
    <button class="sec" onclick="newDoc()">Mới</button>
  </div>
  <div class="row" style="margin-bottom:7px;gap:5px">
    <button class="sm" onclick="ins('\\frac{a}{b}')">Phân số</button>
    <button class="sm" onclick="ins('\\sqrt{x}')">Căn</button>
    <button class="sm" onclick="ins('\\sqrt[n]{x}')">Căn n</button>
    <button class="sm" onclick="ins('x^{2}')">Mũ</button>
    <button class="sm" onclick="ins('x_{i}')">Chỉ số</button>
    <button class="sm" onclick="ins('\\sum_{k=1}^{n} ')">Tổng</button>
    <button class="sm" onclick="ins('\\int_{a}^{b} f(x)\\,dx')">Tích phân</button>
    <button class="sm" onclick="ins('\\lim_{x \\to 0} ')">Giới hạn</button>
    <button class="sm" onclick="ins('\\begin{cases} x+y=1 \\\\ x-y=0 \\end{cases}')">Hệ PT</button>
    <button class="sm" onclick="ins('$$ ... $$')">Khối $$</button>
  </div>
  <textarea id="editor" style="min-height:170px" placeholder="Nội dung..."></textarea>
  <div class="row" style="margin-top:8px">
    <button onclick="saveDoc(false)">Lưu</button>
    <button class="ok" onclick="saveDoc(true)">Lưu &amp; Mở</button>
  </div>
  <div id="status" class="msg"></div>
</div>

<script>
const $=id=>document.getElementById(id);
let lastClipId=-1, whisperPipe=null, whisperLoading=false;

function setMsg(id,t,col){const e=$(id);e.textContent=t;e.style.color=col||'var(--muted)';}
function normLatex(s){
  return s.normalize('NFC')
    .replace(/\\\[/g,'\n$$\n').replace(/\\\]/g,'\n$$\n')
    .replace(/\\\(/g,'$').replace(/\\\)/g,'$');
}

// Parse 16-bit mono PCM WAV directly into Float32Array (works on plain HTTP too!)
function wavToFloat32(buf){
  const dv=new DataView(buf);
  const samples=Math.max(0,(buf.byteLength-44)>>1);
  const f32=new Float32Array(samples);
  for(let i=0;i<samples;i++) f32[i]=dv.getInt16(44+i*2,true)/32768.0;
  return f32;
}

async function ensureWhisper(){
  if(whisperPipe) return whisperPipe;
  if(whisperLoading) return null;
  whisperLoading=true;
  $('whisperBox').style.display='block';
  setMsg('whisperTxt','Đang tải Whisper (chạy trên ĐT, ~40MB lần đầu)...','var(--acc)');
  try{
    const mod=await import('https://cdn.jsdelivr.net/npm/@huggingface/transformers@3');
    mod.env.useBrowserCache=!!(window.caches);
    mod.env.allowLocalModels=false;
    if(mod.env.backends?.onnx?.wasm) mod.env.backends.onnx.wasm.numThreads=1;
    whisperPipe=await mod.pipeline('automatic-speech-recognition','onnx-community/whisper-tiny',{
      progress_callback:(p)=>{
        if(p.progress!=null){
          $('whisperBar').style.width=Math.round(p.progress)+'%';
          setMsg('whisperTxt',`Tải Whisper: ${Math.round(p.progress)}%`,'var(--acc)');
        }
      }
    });
    setMsg('whisperTxt','Whisper sẵn sàng trên điện thoại!','var(--ok)');
    $('whisperBar').style.width='100%';
    whisperLoading=false;
    return whisperPipe;
  }catch(err){
    whisperLoading=false;
    setMsg('whisperTxt','Không tải được Whisper ('+err.message+'). Hãy kiểm tra mạng ĐT hoặc gõ câu hỏi thủ công.','var(--err)');
    return null;
  }
}

async function handleNewClip(clipId,durMs){
  setMsg('voiceInfo',`Đã nhận clip #${clipId} (${(durMs/1000).toFixed(1)}s) từ Mic StickS3!`,'var(--ok)');
  try{
    const r=await fetch('/api/voice/latest.wav?t='+Date.now(),{cache:'no-store'});
    if(!r.ok) return;
    const ab=await r.arrayBuffer();
    const blob=new Blob([ab],{type:'audio/wav'});
    const pl=$('player');
    pl.src=URL.createObjectURL(blob);
    pl.style.display='block';

    if($('autoWhisper').checked){
      const pipe=await ensureWhisper();
      if(!pipe) return;
      setMsg('brainStatus','Điện thoại đang nhận dạng giọng nói...','var(--acc)');
      const audio=wavToFloat32(ab);
      const out=await pipe(audio,{language:'vietnamese',task:'transcribe'});
      const text=(out?.text||'').trim();
      if(text){
        $('queryBox').value=text;
        setMsg('brainStatus','Đã nghe: "'+text+'" — đang tra Wikipedia...','var(--ok)');
        await searchWikiAndPush();
      }else{
        setMsg('brainStatus','Không nghe rõ chữ, hãy bấm nghe lại hoặc gõ tay.','var(--warn)');
      }
    }
  }catch(e){
    setMsg('voiceInfo','Lỗi tải WAV: '+e.message,'var(--err)');
  }
}

async function checkVoiceNow(){
  try{
    const r=await fetch('/api/voice/status',{cache:'no-store'});
    if(!r.ok) throw new Error('HTTP '+r.status);
    const j=await r.json();
    $('connBadge').textContent=(j.mode==='hotspot'?'Hotspot':'AP')+' • '+j.ip;
    $('connBadge').style.color='var(--ok)';
    if(lastClipId===-1){
      lastClipId=j.clipId;
      if(j.clipId>0) setMsg('voiceInfo',`Clip gần nhất #${j.clipId} (${(j.durationMs/1000).toFixed(1)}s)`,'var(--muted)');
    }else if(j.clipId>lastClipId){
      lastClipId=j.clipId;
      handleNewClip(j.clipId,j.durationMs);
    }
  }catch(e){
    $('connBadge').textContent='Mất kết nối S3';
    $('connBadge').style.color='var(--err)';
  }
}

async function triggerMic(){
  setMsg('voiceInfo','Đang kích hoạt Mic trên StickS3...','var(--acc)');
  const r=await fetch('/api/voice/trigger',{method:'POST'});
  if(r.ok) setMsg('voiceInfo','Hãy nói vào StickS3 (nhấn A để gửi sớm)...','var(--ok)');
  else setMsg('voiceInfo','Không gửi được lệnh Mic!','var(--err)');
}

async function searchWikiAndPush(){
  const q=$('queryBox').value.trim();
  if(!q){setMsg('brainStatus','Hãy nhập hoặc thu âm câu hỏi trước.','var(--warn)');return;}
  setMsg('brainStatus','Đang tra Wikipedia tiếng Việt: "'+q+'"...','var(--acc)');
  try{
    const sUrl='https://vi.wikipedia.org/w/api.php?action=query&list=search&srsearch='+encodeURIComponent(q)+'&srlimit=1&origin=*&format=json';
    const sr=await (await fetch(sUrl)).json();
    const hit=sr?.query?.search?.[0];
    if(!hit){
      setMsg('brainStatus','Không tìm thấy trên Wikipedia tiếng Việt. Thử bấm "Copy & Mở Gemini Web"!','var(--warn)');
      return;
    }
    const eUrl='https://vi.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&pageids='+hit.pageid+'&origin=*&format=json';
    const er=await (await fetch(eUrl)).json();
    const page=er?.query?.pages?.[String(hit.pageid)];
    const extract=(page?.extract||'').trim();
    if(!extract){
      setMsg('brainStatus','Trang chưa có tóm tắt. Hãy thử Gemini Web!','var(--warn)');
      return;
    }
    const md=`# ${hit.title}\n\n${extract.slice(0,2200)}\n\n---\nNguồn: Wikipedia tiếng Việt`;
    $('pushTitle').value=hit.title;
    $('pushText').value=md;
    await pushDisplay();
    setMsg('brainStatus','Đã tra & in lên StickS3: '+hit.title,'var(--ok)');
  }catch(e){
    setMsg('brainStatus','Không có Internet trên ĐT hoặc lỗi tra cứu: '+e.message,'var(--err)');
  }
}

async function copyAndOpenGemini(){
  const q=$('queryBox').value.trim();
  if(q && navigator.clipboard){
    try{await navigator.clipboard.writeText(q);}catch(_){}
  }
  setMsg('brainStatus','Đã copy câu hỏi — dán vào Gemini Web, sau đó copy câu trả lời về ô "In nhanh lên S3".','var(--ok)');
  window.open('https://gemini.google.com/app','_blank');
}

async function pushDisplay(){
  const raw=$('pushText').value.trim();
  if(!raw){setMsg('pushStatus','Chưa có nội dung để in!','var(--warn)');return;}
  const title=$('pushTitle').value.trim()||'Phone_Push';
  const content=normLatex(raw);
  const save=$('pushSave').checked?'1':'0';
  const r=await fetch('/api/display',{method:'POST',body:new URLSearchParams({title,content,save})});
  if(r.ok){
    setMsg('pushStatus','Đã in sắc nét lên StickS3'+(save==='1'?' & đã lưu Flash!':' (RAM)!'),'var(--ok)');
    if(save==='1') loadList();
  }else setMsg('pushStatus','Lỗi gửi tới StickS3!','var(--err)');
}

async function loadSta(){
  const r=await fetch('/api/wifi-sta');if(!r.ok)return;
  const j=await r.json();
  $('staSsid').value=j.ssid||'';
}
async function saveSta(){
  const ssid=$('staSsid').value.trim(), pass=$('staPass').value;
  const r=await fetch('/api/wifi-sta',{method:'POST',body:new URLSearchParams({ssid,pass})});
  if(r.ok){$('staPass').value='';setMsg('staStatus','Đã lưu! Vào Menu S3 → Kết nối ĐT (Hotspot) để dùng.','var(--ok)');}
  else setMsg('staStatus','Lỗi lưu Wi-Fi!','var(--err)');
}

function ins(txt){
  const ta=$('editor'),a=ta.selectionStart,b=ta.selectionEnd;
  ta.value=ta.value.slice(0,a)+txt+ta.value.slice(b);
  ta.focus();ta.selectionStart=ta.selectionEnd=a+txt.length;
}
function newDoc(){$('docName').value='';$('editor').value='';setMsg('status','Sẵn sàng tạo tài liệu mới.');}
async function loadList(){
  const r=await fetch('/api/docs');const j=await r.json();
  const pct=j.total?Math.round(j.used*100/j.total):0;
  $('flashInfo').textContent=`${(j.used/1024).toFixed(1)} / ${(j.total/1024).toFixed(0)} KB (${pct}%)`;
  $('flashBar').style.width=pct+'%';
  const box=$('docList');box.innerHTML='';
  if(!j.docs.length){box.innerHTML='<div class="sub">Chưa có tài liệu nào.</div>';return;}
  for(const d of j.docs){
    const el=document.createElement('div');el.className='doc-item';
    el.innerHTML=`<span class="doc-name"></span><span class="doc-sz">${(d.size/1024).toFixed(1)} KB</span>
      <button class="sec sm" onclick="editDoc('${d.name.replace(/'/g,"\\'")}')">Sửa</button>
      <button class="ok sm" onclick="openDoc('${d.name.replace(/'/g,"\\'")}')">Mở</button>
      <button class="del sm" onclick="delDoc('${d.name.replace(/'/g,"\\'")}')">Xóa</button>`;
    el.querySelector('.doc-name').textContent=d.name;
    box.appendChild(el);
  }
}
async function editDoc(name){
  const r=await fetch('/api/doc?name='+encodeURIComponent(name));
  if(!r.ok){setMsg('status','Không đọc được tài liệu!','var(--err)');return;}
  $('docName').value=name;$('editor').value=await r.text();
  setMsg('status','Đang sửa: '+name,'var(--acc)');
}
async function openDoc(name){
  const r=await fetch('/api/open?name='+encodeURIComponent(name),{method:'POST'});
  setMsg('status',r.ok?'Đã mở trên StickS3: '+name:'Lỗi mở!',r.ok?'var(--ok)':'var(--err)');
}
async function delDoc(name){
  if(!confirm('Xóa '+name+'?'))return;
  const r=await fetch('/api/doc?name='+encodeURIComponent(name),{method:'DELETE'});
  if(r.ok){setMsg('status','Đã xóa: '+name,'var(--ok)');loadList();}
}
async function saveDoc(andOpen){
  const name=$('docName').value.trim()||'bai_moi.md';
  const content=normLatex($('editor').value);
  const r=await fetch('/api/doc?open='+(andOpen?'1':'0'),{method:'POST',body:new URLSearchParams({name,content})});
  if(r.ok){const j=await r.json();$('docName').value=j.name;setMsg('status',(andOpen?'Đã lưu & mở: ':'Đã lưu: ')+j.name,'var(--ok)');loadList();}
  else setMsg('status','Lỗi lưu tài liệu!','var(--err)');
}
$('filePick').addEventListener('change',async e=>{
  const f=e.target.files[0];if(!f)return;
  $('docName').value=f.name;$('editor').value=normLatex(await f.text());
  setMsg('status','Đã nạp '+f.name,'var(--ok)');
});

loadList();loadSta();checkVoiceNow();
setInterval(checkVoiceNow,1200);
</script>
</body>
</html>)HTML";

static void addCorsHeaders() {
  g_server.sendHeader("Access-Control-Allow-Origin", "*");
  g_server.sendHeader("Cache-Control", "no-store");
}

static void handleRoot() {
  touchActivity();
  g_server.send_P(200, "text/html; charset=utf-8", INDEX_HTML);
}

static void handleListDocs() {
  touchActivity();
  auto docs = Storage::listDocs();
  String json = "{\"used\":";
  json += String((unsigned long)Storage::usedBytes());
  json += ",\"total\":";
  json += String((unsigned long)Storage::totalBytes());
  json += ",\"docs\":[";
  for (size_t i = 0; i < docs.size(); i++) {
    if (i > 0) json += ",";
    json += "{\"name\":\"";
    json += jsonEscape(docs[i].name);
    json += "\",\"size\":";
    json += String((unsigned long)docs[i].sizeBytes);
    json += "}";
  }
  json += "]}";
  g_server.send(200, "application/json; charset=utf-8", json);
}

static void handleGetDoc() {
  touchActivity();
  String name = Storage::sanitizeName(g_server.arg("name"));
  String content;
  if (!Storage::readDoc(name, content)) {
    g_server.send(404, "text/plain; charset=utf-8", "Not found");
    return;
  }
  g_server.send(200, "text/plain; charset=utf-8", content);
}

static void handleSaveDoc() {
  touchActivity();
  String rawName = g_server.arg("name");
  String content = g_server.arg("content");
  if (rawName.length() == 0) {
    g_server.send(400, "application/json", "{\"error\":\"missing name\"}");
    return;
  }
  String safe = Storage::sanitizeName(rawName);
  String norm = FontMgr::normalizeVietnameseUtf8(content);
  if (!Storage::writeDoc(safe, norm)) {
    g_server.send(500, "application/json", "{\"error\":\"write failed\"}");
    return;
  }
  if (g_server.arg("open") == "1" && g_openCb) {
    g_openCb(safe);
  }
  g_server.send(200, "application/json; charset=utf-8", "{\"ok\":true,\"name\":\"" + jsonEscape(safe) + "\"}");
}

static void handleDeleteDoc() {
  touchActivity();
  String name = Storage::sanitizeName(g_server.arg("name"));
  if (!Storage::deleteDoc(name)) {
    g_server.send(404, "application/json", "{\"error\":\"not found\"}");
    return;
  }
  g_server.send(200, "application/json", "{\"ok\":true}");
}

static void handleOpenDoc() {
  touchActivity();
  String name = Storage::sanitizeName(g_server.arg("name"));
  if (!Storage::docExists(name)) {
    g_server.send(404, "application/json", "{\"error\":\"not found\"}");
    return;
  }
  if (g_openCb) g_openCb(name);
  g_server.send(200, "application/json", "{\"ok\":true}");
}

static void handleVoiceStatus() {
  touchActivity();
  addCorsHeaders();
  const char* modeStr = (g_mode == LINK_HOTSPOT) ? "hotspot" : (g_mode == LINK_AP ? "ap" : "off");
  String json = "{\"clipId\":" + String((unsigned long)VoiceRec::getClipId()) +
                ",\"bytes\":" + String((unsigned long)VoiceRec::getWavLen()) +
                ",\"durationMs\":" + String((unsigned long)VoiceRec::getDurationMs()) +
                ",\"recording\":" + (VoiceRec::isRecording() ? "true" : "false") +
                ",\"mode\":\"" + modeStr +
                "\",\"ip\":\"" + jsonEscape(currentIP()) + "\"}";
  g_server.send(200, "application/json; charset=utf-8", json);
}

static void handleVoiceLatestWav() {
  touchActivity();
  const uint8_t* data = VoiceRec::getWavData();
  size_t len = VoiceRec::getWavLen();
  if (!data || len == 0) {
    addCorsHeaders();
    g_server.send(404, "text/plain", "No clip");
    return;
  }
  addCorsHeaders();
  g_server.setContentLength(len);
  g_server.send(200, "audio/wav", "");
  WiFiClient client = g_server.client();
  size_t off = 0;
  while (off < len && client.connected()) {
    size_t chunk = std::min<size_t>(1024, len - off);
    size_t w = client.write(data + off, chunk);
    if (w == 0) break;
    off += w;
    delay(1);
  }
}

static void handleVoiceTrigger() {
  touchActivity();
  addCorsHeaders();
  if (g_remoteRecCb) g_remoteRecCb();
  g_server.send(200, "application/json", "{\"ok\":true}");
}

static void handleDisplayPush() {
  touchActivity();
  addCorsHeaders();
  String title = g_server.arg("title");
  String content = g_server.arg("content");
  bool saveToFlash = (g_server.arg("save") == "1");
  title.trim();
  if (title.length() == 0) title = "Phone_Push";
  if (content.length() == 0) {
    g_server.send(400, "application/json", "{\"error\":\"empty\"}");
    return;
  }
  if (content.length() > Storage::MAX_DOC_BYTES) {
    g_server.send(413, "application/json", "{\"error\":\"too_large\"}");
    return;
  }
  String norm = FontMgr::normalizeVietnameseUtf8(content);
  if (g_displayCb) {
    g_displayCb(title, norm, saveToFlash);
  }
  g_server.send(200, "application/json", "{\"ok\":true}");
}

static void handleGetWifiSta() {
  touchActivity();
  PhoneLinkConfig c;
  Storage::loadPhoneConfig(c);
  g_server.send(200, "application/json; charset=utf-8",
                "{\"ssid\":\"" + jsonEscape(c.hotspotSsid) + "\"}");
}

static void handleSaveWifiSta() {
  touchActivity();
  PhoneLinkConfig c;
  Storage::loadPhoneConfig(c);
  if (g_server.hasArg("ssid")) {
    c.hotspotSsid = g_server.arg("ssid");
    c.hotspotSsid.trim();
  }
  String pass = g_server.arg("pass");
  if (pass.length() > 0) c.hotspotPass = pass;
  Storage::savePhoneConfig(c);
  g_server.send(200, "application/json", "{\"ok\":true}");
}

static void registerRoutesOnce() {
  if (g_routesAdded) return;
  g_routesAdded = true;
  g_server.on("/", HTTP_GET, handleRoot);
  g_server.on("/api/docs", HTTP_GET, handleListDocs);
  g_server.on("/api/doc", HTTP_GET, handleGetDoc);
  g_server.on("/api/doc", HTTP_POST, handleSaveDoc);
  g_server.on("/api/doc", HTTP_DELETE, handleDeleteDoc);
  g_server.on("/api/open", HTTP_POST, handleOpenDoc);
  g_server.on("/api/voice/status", HTTP_GET, handleVoiceStatus);
  g_server.on("/api/voice/latest.wav", HTTP_GET, handleVoiceLatestWav);
  g_server.on("/api/voice/trigger", HTTP_POST, handleVoiceTrigger);
  g_server.on("/api/display", HTTP_POST, handleDisplayPush);
  g_server.on("/api/wifi-sta", HTTP_GET, handleGetWifiSta);
  g_server.on("/api/wifi-sta", HTTP_POST, handleSaveWifiSta);
  g_server.onNotFound(handleRoot);
}

void setOpenDocCallback(OpenDocCallback cb)           { g_openCb = std::move(cb); }
void setDisplayCallback(DisplayCallback cb)           { g_displayCb = std::move(cb); }
void setRemoteRecordCallback(RemoteRecordCallback cb) { g_remoteRecCb = std::move(cb); }

bool startHotspotLink(const PhoneLinkConfig& cfg, M5Canvas& canvas, const ThemeColors& theme) {
  if (g_mode == LINK_HOTSPOT && WiFi.status() == WL_CONNECTED) return true;
  if (cfg.hotspotSsid.length() == 0) return false;

  if (g_mode != LINK_OFF) stop();

  setCpuFrequencyMhz(160);
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.begin(cfg.hotspotSsid.c_str(), cfg.hotspotPass.c_str());
  WiFi.setTxPower(WIFI_POWER_11dBm);

  String ssidShort = cfg.hotspotSsid;
  if (ssidShort.length() > 26) ssidShort = ssidShort.substring(0, 25) + "…";
  uint32_t t0 = millis();
  while (WiFi.status() != WL_CONNECTED && (millis() - t0 < WIFI_TIMEOUT_MS)) {
    M5.update();
    if (M5.BtnB.wasClicked()) {
      WiFi.disconnect(true);
      WiFi.mode(WIFI_OFF);
      setCpuFrequencyMhz(80);
      return false;
    }
    int pct = (int)((millis() - t0) * 100 / WIFI_TIMEOUT_MS);
    drawConnectUi(canvas, theme, "KẾT NỐI ĐIỆN THOẠI", "Đang vào Hotspot...", ssidShort.c_str(), "B: Hủy", pct);
    delay(100);
  }

  if (WiFi.status() != WL_CONNECTED) {
    WiFi.disconnect(true);
    WiFi.mode(WIFI_OFF);
    setCpuFrequencyMhz(80);
    return false;
  }

  if (MDNS.begin("sticks3")) {
    MDNS.addService("http", "tcp", 80);
    g_mdnsStarted = true;
  }

  registerRoutesOnce();
  g_server.begin();
  g_mode = LINK_HOTSPOT;
  touchActivity();
  return true;
}

bool startApSetup() {
  if (g_mode == LINK_AP) return true;
  if (g_mode != LINK_OFF) stop();

  setCpuFrequencyMhz(160);
  WiFi.mode(WIFI_AP);
  if (!WiFi.softAP(AP_SSID, AP_PASS)) {
    WiFi.mode(WIFI_OFF);
    setCpuFrequencyMhz(80);
    return false;
  }
  WiFi.setTxPower(WIFI_POWER_11dBm);
  delay(80);
  g_dns.start(DNS_PORT, "*", WiFi.softAPIP());

  registerRoutesOnce();
  g_server.begin();
  g_mode = LINK_AP;
  touchActivity();
  return true;
}

void stop() {
  if (g_mode == LINK_OFF) return;
  g_server.stop();
  if (g_mode == LINK_AP) {
    g_dns.stop();
    WiFi.softAPdisconnect(true);
  }
  if (g_mdnsStarted) {
    MDNS.end();
    g_mdnsStarted = false;
  }
  WiFi.disconnect(true);
  WiFi.mode(WIFI_OFF);
  setCpuFrequencyMhz(80);
  VoiceRec::freeBuffer();
  g_mode = LINK_OFF;
}

bool isRunning()   { return g_mode != LINK_OFF; }
LinkMode getMode() { return g_mode; }
uint32_t idleMs()  { return (g_mode != LINK_OFF) ? (millis() - g_lastActivityMs) : 0; }

void tick() {
  if (g_mode == LINK_OFF) return;
  if (g_mode == LINK_AP) g_dns.processNextRequest();
  g_server.handleClient();
}

const char* apSSID() { return AP_SSID; }
const char* apPass() { return AP_PASS; }
String currentIP() {
  return (g_mode == LINK_HOTSPOT) ? WiFi.localIP().toString() : WiFi.softAPIP().toString();
}
String mdnsUrl() {
  return (g_mode == LINK_HOTSPOT) ? "http://sticks3.local" : "http://192.168.4.1";
}

} // namespace WebPortal
