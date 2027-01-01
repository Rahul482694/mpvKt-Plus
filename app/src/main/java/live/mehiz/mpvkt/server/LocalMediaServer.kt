package live.mehiz.mpvkt.server

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import live.mehiz.mpvkt.ui.home.MediaLibraryItem
import live.mehiz.mpvkt.ui.home.queryMediaLibrary
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Strictly read-only, password-free local HTTP/1.1 media server broadcasting device videos
 * over the local Wi-Fi/hotspot network.
 *
 * Guarantees:
 * - Only GET and HEAD are accepted (405 for all write methods).
 * - Serves only MediaStore video entries by numeric ID (zero path-traversal surface).
 * - Never writes to local files, Room database, watch history, or playback positions.
 * - Full HTTP Range (206 Partial Content) support for instant browser/VLC/mpv seeking.
 */
class LocalMediaServer(
  private val context: Context,
  private val serverName: String,
  private val onCatalogUpdated: (Int) -> Unit = {},
) {
  private val running = AtomicBoolean(false)
  private var serverSocket: ServerSocket? = null
  private var acceptThread: Thread? = null
  private var executor: ExecutorService? = null

  @Volatile
  var boundPort: Int = -1
    private set

  @Volatile
  private var catalogCache: List<VideoEntry> = emptyList()

  @Volatile
  private var catalogLoadedAt: Long = 0L

  private val thumbCache = object : LruCache<Long, ByteArray>(24 * 1024 * 1024) {
    override fun sizeOf(key: Long, value: ByteArray): Int = value.size
  }

  private data class VideoEntry(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
  )

  fun start(preferredPort: Int = DEFAULT_PORT): Int {
    if (running.get() && boundPort > 0) return boundPort
    var socket: ServerSocket? = null
    for (candidate in preferredPort..(preferredPort + 10)) {
      try {
        socket = ServerSocket().apply {
          reuseAddress = true
          bind(InetSocketAddress(candidate))
        }
        boundPort = candidate
        break
      } catch (_: Exception) {
        runCatching { socket?.close() }
        socket = null
      }
    }
    val bound = socket ?: error("No free port available in $preferredPort..${preferredPort + 10}")
    serverSocket = bound
    running.set(true)
    executor = Executors.newCachedThreadPool()

    // Warm catalog count immediately.
    val initial = getCatalog(forceRefresh = true)
    onCatalogUpdated(initial.size)

    acceptThread = Thread({
      while (running.get()) {
        try {
          val client = bound.accept()
          executor?.execute { handleClient(client) }
        } catch (_: Exception) {
          if (running.get()) Log.w(TAG, "Accept error on port $boundPort")
        }
      }
    }, "mpv-ui-http-accept").apply {
      isDaemon = true
      start()
    }
    return boundPort
  }

  fun stop() {
    if (!running.compareAndSet(true, false)) return
    runCatching { serverSocket?.close() }
    serverSocket = null
    executor?.shutdownNow()
    executor = null
    acceptThread?.join(1000)
    acceptThread = null
    boundPort = -1
    thumbCache.evictAll()
  }

  private fun getCatalog(forceRefresh: Boolean = false): List<VideoEntry> {
    val now = System.currentTimeMillis()
    if (!forceRefresh && catalogCache.isNotEmpty() && now - catalogLoadedAt < 5_000L) {
      return catalogCache
    }
    val items: List<MediaLibraryItem> = runCatching { queryMediaLibrary(context) }.getOrDefault(emptyList())
    val mapped = items.mapNotNull { item ->
      val id = runCatching { ContentUris.parseId(item.uri) }.getOrNull() ?: return@mapNotNull null
      val mime = item.mimeType?.takeIf { it.startsWith("video/") } ?: guessMimeType(item.name)
      VideoEntry(
        id = id,
        uri = item.uri,
        name = item.name,
        size = item.size,
        durationMs = item.duration ?: 0L,
        width = item.width,
        height = item.height,
        mimeType = mime,
      )
    }
    catalogCache = mapped
    catalogLoadedAt = now
    onCatalogUpdated(mapped.size)
    return mapped
  }

  private fun handleClient(socket: Socket) {
    socket.use { sock ->
      sock.soTimeout = 30_000
      val input = BufferedInputStream(sock.getInputStream())
      val output = BufferedOutputStream(sock.getOutputStream())
      try {
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase(Locale.US)
        val rawPath = parts[1].substringBefore('?')
        val path = runCatching { URLDecoder.decode(rawPath, "UTF-8") }.getOrDefault(rawPath)

        val headers = mutableMapOf<String, String>()
        while (true) {
          val line = readLine(input) ?: break
          if (line.isEmpty()) break
          val sep = line.indexOf(':')
          if (sep > 0) {
            headers[line.substring(0, sep).trim().lowercase(Locale.US)] = line.substring(sep + 1).trim()
          }
        }

        if (method != "GET" && method != "HEAD") {
          sendText(
            output,
            405,
            "Method Not Allowed",
            "Read-only server: only GET and HEAD are allowed.",
            headOnly = method == "HEAD",
          )
          return
        }
        val headOnly = method == "HEAD"

        when {
          path == "/" || path == "/index.html" -> {
            val html = buildIndexHtml(getCatalog(forceRefresh = true))
            sendBytes(output, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8), headOnly)
          }

          path == "/api/videos" -> {
            val json = buildVideosJson(getCatalog(forceRefresh = true))
            sendBytes(output, 200, "OK", "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8), headOnly)
          }

          path.startsWith("/thumb/") -> {
            val id = path.removePrefix("/thumb/").toLongOrNull()
            val entry = id?.let { target -> getCatalog().firstOrNull { it.id == target } }
            if (entry == null) {
              sendText(output, 404, "Not Found", "Video not found", headOnly)
              return
            }
            val jpg = loadThumbnail(entry)
            if (jpg == null) {
              sendText(output, 404, "Not Found", "Thumbnail unavailable", headOnly)
            } else {
              sendBytes(
                output,
                200,
                "OK",
                "image/jpeg",
                jpg,
                headOnly,
                extraHeaders = mapOf("Cache-Control" to "public, max-age=600"),
              )
            }
          }

          path.startsWith("/stream/") -> {
            val id = path.removePrefix("/stream/").substringBefore('/').toLongOrNull()
            val entry = id?.let { target -> getCatalog().firstOrNull { it.id == target } }
            if (entry == null) {
              sendText(output, 404, "Not Found", "Video not found", headOnly)
              return
            }
            streamVideo(output, entry, headers["range"], headOnly)
          }

          else -> sendText(output, 404, "Not Found", "Not found", headOnly)
        }
      } catch (_: Exception) {
        // Client disconnected or aborted stream — normal during video seeking.
      }
    }
  }

  private fun streamVideo(
    output: BufferedOutputStream,
    entry: VideoEntry,
    rangeHeader: String?,
    headOnly: Boolean,
  ) {
    val pfd = runCatching { context.contentResolver.openFileDescriptor(entry.uri, "r") }.getOrNull()
    if (pfd == null) {
      sendText(output, 404, "Not Found", "Unable to open video", headOnly)
      return
    }
    pfd.use { descriptor ->
      val statSize = descriptor.statSize
      val totalLength = if (statSize > 0L) statSize else entry.size
      if (totalLength <= 0L) {
        sendText(output, 404, "Not Found", "Video is empty", headOnly)
        return
      }

      val parsedRange = parseRange(rangeHeader, totalLength)
      if (rangeHeader != null && parsedRange == null) {
        val hdr = buildString {
          append("HTTP/1.1 416 Range Not Satisfiable\r\n")
          append("Content-Range: bytes */$totalLength\r\n")
          append("Accept-Ranges: bytes\r\n")
          append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(Charsets.US_ASCII))
        output.flush()
        return
      }

      val start = parsedRange?.first ?: 0L
      val end = parsedRange?.second ?: (totalLength - 1L)
      val contentLength = (end - start + 1L).coerceAtLeast(0L)
      val statusLine = if (parsedRange != null) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
      val safeFileName = entry.name.replace("\"", "").replace("\r", "").replace("\n", "")

      val headerText = buildString {
        append("$statusLine\r\n")
        append("Content-Type: ${entry.mimeType}\r\n")
        append("Content-Length: $contentLength\r\n")
        append("Accept-Ranges: bytes\r\n")
        append("Content-Disposition: inline; filename=\"$safeFileName\"\r\n")
        append("Access-Control-Allow-Origin: *\r\n")
        if (parsedRange != null) {
          append("Content-Range: bytes $start-$end/$totalLength\r\n")
        }
        append("Connection: close\r\n\r\n")
      }
      output.write(headerText.toByteArray(Charsets.US_ASCII))
      output.flush()
      if (headOnly || contentLength == 0L) return

      FileInputStream(descriptor.fileDescriptor).use { fis ->
        if (start > 0L) {
          val channel = fis.channel
          channel.position(start)
        }
        val buf = ByteArray(64 * 1024)
        var remaining = contentLength
        while (remaining > 0L && running.get()) {
          val toRead = minOf(buf.size.toLong(), remaining).toInt()
          val read = fis.read(buf, 0, toRead)
          if (read <= 0) break
          output.write(buf, 0, read)
          remaining -= read
        }
        output.flush()
      }
    }
  }

  private fun parseRange(header: String?, totalLength: Long): Pair<Long, Long>? {
    if (header == null || !header.startsWith("bytes=", ignoreCase = true)) return null
    val spec = header.substring(6).substringBefore(',').trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    val startStr = spec.substring(0, dash).trim()
    val endStr = spec.substring(dash + 1).trim()
    return when {
      startStr.isEmpty() && endStr.isNotEmpty() -> {
        val suffix = endStr.toLongOrNull() ?: return null
        if (suffix <= 0L) return null
        val start = (totalLength - suffix).coerceAtLeast(0L)
        start to (totalLength - 1L)
      }
      startStr.isNotEmpty() && endStr.isEmpty() -> {
        val start = startStr.toLongOrNull() ?: return null
        if (start < 0L || start >= totalLength) return null
        start to (totalLength - 1L)
      }
      startStr.isNotEmpty() && endStr.isNotEmpty() -> {
        val start = startStr.toLongOrNull() ?: return null
        val end = endStr.toLongOrNull() ?: return null
        if (start < 0L || start >= totalLength || end < start) return null
        start to end.coerceAtMost(totalLength - 1L)
      }
      else -> null
    }
  }

  private fun loadThumbnail(entry: VideoEntry): ByteArray? {
    thumbCache.get(entry.id)?.let { return it }
    val bitmap: Bitmap? = runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(entry.uri, Size(480, 270), null)
      } else {
        @Suppress("DEPRECATION")
        MediaStore.Video.Thumbnails.getThumbnail(
          context.contentResolver,
          entry.id,
          MediaStore.Video.Thumbnails.MINI_KIND,
          null,
        )
      }
    }.getOrNull() ?: runCatching {
      val retriever = MediaMetadataRetriever()
      try {
        retriever.setDataSource(context, entry.uri)
        retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
      } finally {
        runCatching { retriever.release() }
      }
    }.getOrNull() ?: return null

    return try {
      val out = ByteArrayOutputStream()
      bitmap.compress(Bitmap.CompressFormat.JPEG, 76, out)
      val bytes = out.toByteArray()
      thumbCache.put(entry.id, bytes)
      bytes
    } finally {
      if (!bitmap.isRecycled) bitmap.recycle()
    }
  }

  private fun readLine(input: BufferedInputStream): String? {
    val baos = ByteArrayOutputStream(128)
    var prev = -1
    var count = 0
    while (count < 8192) {
      val b = input.read()
      if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1").trimEnd('\r')
      if (b == '\n'.code) {
        val bytes = baos.toByteArray()
        val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
        return String(bytes, 0, len, Charsets.ISO_8859_1)
      }
      baos.write(b)
      prev = b
      count++
    }
    return baos.toString("ISO-8859-1").trimEnd('\r')
  }

  private fun sendText(
    output: BufferedOutputStream,
    code: Int,
    reason: String,
    text: String,
    headOnly: Boolean,
  ) {
    sendBytes(output, code, reason, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8), headOnly)
  }

  private fun sendBytes(
    output: BufferedOutputStream,
    code: Int,
    reason: String,
    contentType: String,
    bytes: ByteArray,
    headOnly: Boolean,
    extraHeaders: Map<String, String> = emptyMap(),
  ) {
    val header = buildString {
      append("HTTP/1.1 $code $reason\r\n")
      append("Content-Type: $contentType\r\n")
      append("Content-Length: ${bytes.size}\r\n")
      append("Access-Control-Allow-Origin: *\r\n")
      extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
      append("Connection: close\r\n\r\n")
    }
    output.write(header.toByteArray(Charsets.US_ASCII))
    if (!headOnly) output.write(bytes)
    output.flush()
  }

  private fun buildVideosJson(items: List<VideoEntry>): String = buildString {
    append('[')
    items.forEachIndexed { idx, v ->
      if (idx > 0) append(',')
      append('{')
      append("\"id\":${v.id},")
      append("\"name\":\"${escapeJson(v.name)}\",")
      append("\"size\":${v.size},")
      append("\"durationMs\":${v.durationMs},")
      append("\"width\":${v.width},")
      append("\"height\":${v.height},")
      append("\"mimeType\":\"${escapeJson(v.mimeType)}\",")
      append("\"streamUrl\":\"/stream/${v.id}\",")
      append("\"thumbUrl\":\"/thumb/${v.id}\"")
      append('}')
    }
    append(']')
  }

  private fun buildIndexHtml(items: List<VideoEntry>): String {
    val safeName = escapeHtml(serverName)
    val json = buildVideosJson(items).replace("</", "<\\/")
    return """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>$safeName · MPV UI</title>
<style>
:root{color-scheme:dark;--bg:#0f1014;--card:#191b22;--border:#2a2e3a;--text:#f1f3f8;--muted:#9aa3b2;--accent:#b5c7ff}
*{box-sizing:border-box}
body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:var(--bg);color:var(--text)}
header{position:sticky;top:0;z-index:10;background:rgba(15,16,20,.92);backdrop-filter:blur(12px);border-bottom:1px solid var(--border);padding:14px 18px;display:flex;flex-wrap:wrap;gap:12px;align-items:center;justify-content:space-between}
.brand{display:flex;align-items:center;gap:10px}
.dot{width:10px;height:10px;border-radius:50%;background:#4ade80;box-shadow:0 0 8px #4ade80}
h1{font-size:18px;margin:0;font-weight:600}
.badge{font-size:12px;color:var(--muted);border:1px solid var(--border);border-radius:999px;padding:3px 10px}
input[type=search]{background:var(--card);border:1px solid var(--border);color:var(--text);border-radius:999px;padding:9px 14px;min-width:220px;flex:1;max-width:380px;outline:none;font-size:14px}
input[type=search]:focus{border-color:var(--accent)}
main{max-width:1280px;margin:0 auto;padding:18px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(230px,1fr));gap:16px}
.card{background:var(--card);border:1px solid var(--border);border-radius:14px;overflow:hidden;cursor:pointer;transition:transform .12s,border-color .12s;display:flex;flex-direction:column}
.card:hover{transform:translateY(-2px);border-color:var(--accent)}
.thumb{position:relative;aspect-ratio:16/9;background:#090a0d;overflow:hidden}
.thumb img{width:100%;height:100%;object-fit:cover;display:block}
.dur{position:absolute;right:8px;bottom:8px;background:rgba(0,0,0,.78);color:#fff;font-size:12px;padding:2px 6px;border-radius:6px;font-variant-numeric:tabular-nums}
.meta{padding:11px 12px}
.title{font-size:14px;font-weight:500;line-height:1.35;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;word-break:break-word}
.sub{font-size:12px;color:var(--muted);margin-top:4px}
.empty{text-align:center;color:var(--muted);padding:64px 16px}
.modal{position:fixed;inset:0;background:rgba(0,0,0,.9);z-index:50;display:none;flex-direction:column;justify-content:center;align-items:center;padding:16px}
.modal.open{display:flex}
.player-wrap{width:100%;max-width:1080px;display:flex;flex-direction:column;gap:12px}
.player-top{display:flex;align-items:center;justify-content:space-between;gap:10px}
.player-title{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.actions{display:flex;gap:8px;flex-shrink:0}
button{background:var(--card);color:var(--text);border:1px solid var(--border);border-radius:999px;padding:7px 14px;font-size:13px;cursor:pointer}
button:hover{border-color:var(--accent)}
video{width:100%;max-height:74vh;background:#000;border-radius:12px;outline:none}
</style>
</head>
<body>
<header>
  <div class="brand">
    <span class="dot"></span>
    <h1>$safeName</h1>
    <span class="badge" id="count">${items.size} videos · Read-only</span>
  </div>
  <input id="q" type="search" placeholder="Search videos..." autocomplete="off">
</header>
<main>
  <div id="grid" class="grid"></div>
  <div id="empty" class="empty" style="display:none">No videos found.</div>
</main>
<div id="modal" class="modal" role="dialog" aria-modal="true">
  <div class="player-wrap">
    <div class="player-top">
      <div class="player-title" id="ptitle"></div>
      <div class="actions">
        <button id="copyBtn" type="button">Copy stream link</button>
        <button id="closeBtn" type="button">Close</button>
      </div>
    </div>
    <video id="video" controls playsinline></video>
    <div style="display:flex;justify-content:space-between;gap:8px">
      <button id="prevBtn" type="button">← Previous</button>
      <button id="nextBtn" type="button">Next →</button>
    </div>
  </div>
</div>
<script>
const VIDEOS=$json;
let filtered=[...VIDEOS];
let currentIdx=-1;
const grid=document.getElementById('grid');
const empty=document.getElementById('empty');
const count=document.getElementById('count');
const modal=document.getElementById('modal');
const video=document.getElementById('video');
const ptitle=document.getElementById('ptitle');
const copyBtn=document.getElementById('copyBtn');
function fmtSize(b){if(!b)return '';const u=['B','KB','MB','GB'];let i=0,n=b;while(n>=1024&&i<3){n/=1024;i++}return n.toFixed(i?1:0)+' '+u[i]}
function fmtDur(ms){if(!ms||ms<=0)return '';const s=Math.floor(ms/1000),h=Math.floor(s/3600),m=Math.floor((s%3600)/60),r=s%60;return h?h+':'+String(m).padStart(2,'0')+':'+String(r).padStart(2,'0'):m+':'+String(r).padStart(2,'0')}
function render(){
  grid.innerHTML='';
  count.textContent=filtered.length+' videos · Read-only';
  empty.style.display=filtered.length?'none':'block';
  filtered.forEach((v,i)=>{
    const card=document.createElement('div');
    card.className='card';
    const thumb=document.createElement('div');
    thumb.className='thumb';
    const img=document.createElement('img');
    img.loading='lazy';
    img.src=v.thumbUrl;
    img.alt='';
    thumb.appendChild(img);
    const d=fmtDur(v.durationMs);
    if(d){const dur=document.createElement('span');dur.className='dur';dur.textContent=d;thumb.appendChild(dur)}
    const meta=document.createElement('div');
    meta.className='meta';
    const t=document.createElement('div');
    t.className='title';
    t.textContent=v.name;
    const s=document.createElement('div');
    s.className='sub';
    const res=v.width&&v.height?Math.min(v.width,v.height)+'p':'';
    s.textContent=[res,fmtSize(v.size)].filter(Boolean).join(' · ');
    meta.appendChild(t);meta.appendChild(s);
    card.appendChild(thumb);card.appendChild(meta);
    card.onclick=()=>openPlayer(i);
    grid.appendChild(card);
  });
}
function openPlayer(idx){
  if(idx<0||idx>=filtered.length)return;
  currentIdx=idx;
  const v=filtered[idx];
  ptitle.textContent=v.name;
  video.src=v.streamUrl;
  modal.classList.add('open');
  video.play().catch(()=>{});
}
function closePlayer(){
  video.pause();
  video.removeAttribute('src');
  video.load();
  modal.classList.remove('open');
}
document.getElementById('closeBtn').onclick=closePlayer;
document.getElementById('prevBtn').onclick=()=>openPlayer(currentIdx-1);
document.getElementById('nextBtn').onclick=()=>openPlayer(currentIdx+1);
copyBtn.onclick=async()=>{
  if(currentIdx<0)return;
  const url=location.origin+filtered[currentIdx].streamUrl;
  try{await navigator.clipboard.writeText(url);copyBtn.textContent='Copied!';setTimeout(()=>copyBtn.textContent='Copy stream link',1200)}
  catch{prompt('Stream URL:',url)}
};
modal.onclick=(e)=>{if(e.target===modal)closePlayer()};
document.addEventListener('keydown',(e)=>{if(e.key==='Escape')closePlayer()});
document.getElementById('q').oninput=(e)=>{
  const q=e.target.value.trim().toLowerCase();
  filtered=q?VIDEOS.filter(v=>v.name.toLowerCase().includes(q)):[...VIDEOS];
  render();
};
render();
</script>
</body>
</html>
    """.trimIndent()
  }

  private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "mov" -> "video/quicktime"
    "avi" -> "video/x-msvideo"
    "3gp" -> "video/3gpp"
    "ts" -> "video/mp2t"
    else -> "application/octet-stream"
  }

  private fun escapeJson(s: String): String = buildString(s.length) {
    for (ch in s) {
      when (ch) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> if (ch.code < 0x20) append(String.format(Locale.US, "\\u%04x", ch.code)) else append(ch)
      }
    }
  }

  private fun escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

  companion object {
    private const val TAG = "LocalMediaServer"
    const val DEFAULT_PORT = 8080
  }
}
