package live.mehiz.mpvkt.torrent

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo

/** One playable video entry inside a multi-file or single-file torrent. */
internal data class TorrentVideoFile(
  val index: Int,
  val name: String,
  val path: String,
  val size: Long,
)

/** Resolved torrent metadata ready to pick a file and begin streaming. */
internal data class PreparedTorrent(
  val infoHash: String,
  val name: String,
  val videoFiles: List<TorrentVideoFile>,
  internal val torrentInfo: TorrentInfo,
)

/** Ready-to-play loopback HTTP URL for the chosen torrent video file. */
internal data class TorrentStreamSession(
  val streamUrl: String,
  val title: String,
  val infoHash: String,
  val totalBytes: Long,
)

/** Live streaming telemetry rendered as a compact pill inside the player. */
internal data class TorrentStreamStats(
  val active: Boolean = false,
  val title: String = "",
  val peers: Int = 0,
  val seeds: Int = 0,
  val downloadRateBps: Long = 0L,
  val bufferedPercent: Int = 0,
  val totalBytes: Long = 0L,
  val downloadedBytes: Long = 0L,
  val statusText: String = "",
  val error: String? = null,
)

/**
 * In-app WebTorrent-style streaming engine powered by libtorrent4j (MIT).
 *
 * Connects directly to peers via DHT/trackers, downloads pieces in streaming
 * order (first pieces + tail piece for MP4 moov atoms), and serves the active
 * video file over a private 127.0.0.1 HTTP Range proxy so mpv can start
 * immediately and seek to any un-downloaded offset on demand.
 */
internal object TorrentStreamEngine {
  private const val TAG = "TorrentStream"
  private const val CACHE_DIR_NAME = "torrent-stream-cache"

  // Hard cap on temporary downloaded pieces on device storage (1.5 GB).
  private const val MAX_CACHE_BYTES = 1536L * 1024L * 1024L

  // Clean up orphaned session folders older than 24 hours on startup.
  private const val ORPHAN_MAX_AGE_MS = 24L * 60L * 60L * 1000L

  private const val METADATA_TIMEOUT_SEC = 45
  private const val PIECE_WAIT_TIMEOUT_MS = 35_000L
  private const val SLIDING_WINDOW_PIECES = 10

  private val VIDEO_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "avi", "mov", "m4v", "mpg", "mpeg", "ts", "m2ts",
    "flv", "wmv", "3gp", "ogv", "iso", "vob", "rmvb",
  )

  private val lock = Any()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private var sessionManager: SessionManager? = null
  private var activeHandle: TorrentHandle? = null
  private var activeInfoHash: String? = null
  private var activeTorrentDir: File? = null
  private var activeProxy: TorrentStreamServer? = null
  private var statsJob: Job? = null

  private val _stats = MutableStateFlow(TorrentStreamStats())
  val stats: StateFlow<TorrentStreamStats> = _stats.asStateFlow()

  fun isMagnetLink(text: String?): Boolean {
    val trimmed = text?.trim()?.lowercase(Locale.ROOT) ?: return false
    return trimmed.startsWith("magnet:?xt=") || trimmed.startsWith("magnet:?")
  }

  fun firstMagnetLink(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val match = Regex("""magnet:\?[^\s"'<>]+""", RegexOption.IGNORE_CASE).find(text)
    return match?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
  }

  fun cacheRoot(context: Context): File = File(context.cacheDir, CACHE_DIR_NAME)

  private fun ensureSessionLocked(context: Context): SessionManager {
    sessionManager?.let {
      if (it.isRunning) return it
    }
    val settings = SettingsPack().apply {
      connectionsLimit(80)
      activeDownloads(2)
      downloadRateLimit(0)
      uploadRateLimit(256 * 1024)
    }
    val manager = SessionManager()
    manager.start(SessionParams(settings))
    sessionManager = manager
    pruneCacheLocked(context, excludeHash = activeInfoHash)
    return manager
  }

  /**
   * Fetches metadata for a magnet link or parses `.torrent` file bytes,
   * returning all playable video files sorted largest-first.
   */
  suspend fun prepareMagnet(
    context: Context,
    magnetUri: String,
    onStatus: (String) -> Unit = {},
  ): PreparedTorrent = withContext(Dispatchers.IO) {
    onStatus("Connecting to peers…")
    val tempDir = File(cacheRoot(context), "_meta").apply { mkdirs() }
    val rawBytes = try {
      val manager = synchronized(lock) { ensureSessionLocked(context) }
      onStatus("Fetching torrent metadata…")
      manager.fetchMagnet(magnetUri, METADATA_TIMEOUT_SEC, tempDir)
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      throw IllegalStateException("Could not fetch torrent metadata: ${t.message ?: "network error"}", t)
    } finally {
      runCatching { tempDir.deleteRecursively() }
    }
    if (rawBytes == null || rawBytes.isEmpty()) {
      throw IllegalStateException("No peers responded with torrent metadata. Try another torrent or check your connection.")
    }
    decodeTorrent(rawBytes)
  }

  suspend fun prepareTorrentBytes(bytes: ByteArray): PreparedTorrent = withContext(Dispatchers.IO) {
    if (bytes.isEmpty()) {
      throw IllegalStateException("The selected .torrent file is empty.")
    }
    decodeTorrent(bytes)
  }

  private fun decodeTorrent(bytes: ByteArray): PreparedTorrent {
    val info = try {
      TorrentInfo.bdecode(bytes)
    } catch (t: Throwable) {
      throw IllegalStateException("Invalid or corrupted torrent file.", t)
    }
    if (!info.isValid) {
      throw IllegalStateException("Invalid torrent metadata.")
    }
    val storage = info.files()
    val videoFiles = (0 until storage.numFiles()).mapNotNull { idx ->
      val path = storage.filePath(idx)
      val name = storage.fileName(idx).ifBlank { path.substringAfterLast('/') }
      val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
      val size = storage.fileSize(idx)
      if (ext in VIDEO_EXTENSIONS && size > 0L) {
        TorrentVideoFile(index = idx, name = name, path = path, size = size)
      } else {
        null
      }
    }.sortedByDescending { it.size }

    if (videoFiles.isEmpty()) {
      throw IllegalStateException("No playable video files found in this torrent.")
    }
    return PreparedTorrent(
      infoHash = info.infoHash().toHex(),
      name = info.name().ifBlank { videoFiles.first().name },
      videoFiles = videoFiles,
      torrentInfo = info,
    )
  }

  /**
   * Starts streaming [fileIndex] from [prepared] over a private loopback HTTP
   * Range server. Unselected files are set to [Priority.IGNORE] so we never
   * waste data or storage.
   */
  suspend fun startStream(
    context: Context,
    prepared: PreparedTorrent,
    fileIndex: Int,
  ): TorrentStreamSession = withContext(Dispatchers.IO) {
    stopStream(deleteFiles = true)

    val info = prepared.torrentInfo
    val storage = info.files()
    val chosenFile = prepared.videoFiles.firstOrNull { it.index == fileIndex }
      ?: throw IllegalStateException("Selected video file is no longer available.")

    val torrentDir = File(cacheRoot(context), prepared.infoHash).apply { mkdirs() }
    torrentDir.setLastModified(System.currentTimeMillis())

    val priorities = Array(storage.numFiles()) { idx ->
      if (idx == fileIndex) Priority.DEFAULT else Priority.IGNORE
    }

    val handle: TorrentHandle
    synchronized(lock) {
      pruneCacheLocked(context, excludeHash = prepared.infoHash)
      val manager = ensureSessionLocked(context)
      manager.find(info.infoHash())?.let { existing ->
        runCatching { manager.remove(existing, SessionHandle.DELETE_FILES) }
      }
      manager.download(
        info,
        torrentDir,
        null,
        priorities,
        null,
        TorrentFlags.SEQUENTIAL_DOWNLOAD,
      )
      handle = manager.find(info.infoHash())
        ?: throw IllegalStateException("Failed to start torrent download.")
      activeHandle = handle
      activeInfoHash = prepared.infoHash
      activeTorrentDir = torrentDir
    }

    val pieceLength = info.pieceLength().toLong()
    val fileOffset = storage.fileOffset(fileIndex)
    val fileSize = chosenFile.size
    val firstPiece = (fileOffset / pieceLength).toInt()
    val lastPiece = ((fileOffset + fileSize - 1) / pieceLength).toInt()
      .coerceAtMost(info.numPieces() - 1)

    // Prioritize the start of the video + the last pieces (MP4 moov/MKV cues).
    prioritizeWindow(handle, firstPiece, firstPiece, lastPiece)
    if (lastPiece > firstPiece) {
      runCatching { handle.setPieceDeadline(lastPiece, 500) }
      if (lastPiece - 1 > firstPiece) {
        runCatching { handle.setPieceDeadline(lastPiece - 1, 800) }
      }
    }

    val outputFile = File(storage.filePath(fileIndex, torrentDir.absolutePath))
    val proxy = TorrentStreamServer(
      handle = handle,
      file = outputFile,
      fileOffset = fileOffset,
      fileSize = fileSize,
      pieceLength = pieceLength,
      firstPiece = firstPiece,
      lastPiece = lastPiece,
      mimeType = mimeTypeFor(chosenFile.name),
      onError = { message ->
        _stats.value = _stats.value.copy(error = message, statusText = message)
      },
    )
    proxy.start()
    synchronized(lock) { activeProxy = proxy }

    _stats.value = TorrentStreamStats(
      active = true,
      title = chosenFile.name,
      totalBytes = fileSize,
      statusText = "Connecting to peers…",
    )

    statsJob?.cancel()
    statsJob = scope.launch {
      while (isActive) {
        val current = synchronized(lock) { activeHandle } ?: break
        if (!runCatching { current.isValid }.getOrDefault(false)) break
        try {
          val st = current.status()
          val total = st.totalWanted().takeIf { it > 0L } ?: fileSize
          val done = st.totalWantedDone().coerceIn(0L, total)
          val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
          val peers = st.numPeers()
          val seeds = st.numSeeds()
          val rate = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
          val err = st.errorCode()?.let { if (it.value() != 0) it.message() else null }
          val statusText = when {
            err != null -> "Error: $err"
            done >= total && total > 0L -> "Buffered 100%"
            peers == 0 -> "Finding peers…"
            rate == 0L -> "Connected ($peers peers)"
            else -> "Streaming"
          }
          _stats.value = _stats.value.copy(
            active = true,
            peers = peers,
            seeds = seeds,
            downloadRateBps = rate,
            bufferedPercent = pct,
            totalBytes = total,
            downloadedBytes = done,
            statusText = statusText,
            error = err ?: _stats.value.error?.takeIf { peers == 0 },
          )
        } catch (_: Throwable) {
          break
        }
        delay(500)
      }
    }

    TorrentStreamSession(
      streamUrl = proxy.url,
      title = chosenFile.name,
      infoHash = prepared.infoHash,
      totalBytes = fileSize,
    )
  }

  /** Stops the active torrent stream and deletes its temporary cache folder. */
  fun stopStream(deleteFiles: Boolean = true) {
    statsJob?.cancel()
    statsJob = null
    val proxy: TorrentStreamServer?
    val handle: TorrentHandle?
    val manager: SessionManager?
    val dir: File?
    synchronized(lock) {
      proxy = activeProxy
      handle = activeHandle
      manager = sessionManager
      dir = activeTorrentDir
      activeProxy = null
      activeHandle = null
      activeInfoHash = null
      activeTorrentDir = null
    }
    runCatching { proxy?.stop() }
    if (handle != null && manager != null) {
      runCatching {
        if (deleteFiles) {
          manager.remove(handle, SessionHandle.DELETE_FILES)
        } else {
          manager.remove(handle)
        }
      }
    }
    if (deleteFiles && dir != null) {
      scope.launch {
        runCatching { dir.deleteRecursively() }
      }
    }
    _stats.value = TorrentStreamStats()
  }

  /** Deletes all temporary torrent streaming data on disk. */
  fun clearCache(context: Context) {
    stopStream(deleteFiles = true)
    scope.launch {
      runCatching { cacheRoot(context).deleteRecursively() }
    }
  }

  private fun prioritizeWindow(
    handle: TorrentHandle,
    startPiece: Int,
    firstPiece: Int,
    lastPiece: Int,
  ) {
    runCatching {
      val clampedStart = startPiece.coerceIn(firstPiece, lastPiece)
      val end = (clampedStart + SLIDING_WINDOW_PIECES - 1).coerceAtMost(lastPiece)
      handle.clearPieceDeadlines()
      for (p in clampedStart..end) {
        val offset = p - clampedStart
        handle.setPieceDeadline(p, 200 + offset * 250)
      }
    }
  }

  /** Keeps total torrent cache under [MAX_CACHE_BYTES], deleting oldest dirs first. */
  private fun pruneCacheLocked(context: Context, excludeHash: String?) {
    try {
      val root = cacheRoot(context)
      if (!root.exists()) return
      val now = System.currentTimeMillis()
      val dirs = root.listFiles()?.filter { it.isDirectory && it.name != excludeHash } ?: return
      // Drop orphaned folders older than 24 hours immediately.
      for (dir in dirs) {
        if (now - dir.lastModified() > ORPHAN_MAX_AGE_MS) {
          runCatching { dir.deleteRecursively() }
        }
      }
      val remaining = root.listFiles()
        ?.filter { it.isDirectory && it.name != excludeHash }
        ?.sortedBy { it.lastModified() }
        .orEmpty()
      var total = remaining.sumOf { dirSize(it) }
      for (dir in remaining) {
        if (total <= MAX_CACHE_BYTES) break
        val size = dirSize(dir)
        if (dir.deleteRecursively()) total -= size
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Cache prune failed: ${t.message}")
    }
  }

  private fun dirSize(dir: File): Long = runCatching {
    dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
  }.getOrDefault(0L)

  private fun mimeTypeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "avi" -> "video/x-msvideo"
    "mov" -> "video/quicktime"
    "ts", "m2ts" -> "video/mp2t"
    "3gp" -> "video/3gpp"
    "ogv" -> "video/ogg"
    else -> "application/octet-stream"
  }

  /**
   * Private 127.0.0.1 HTTP/1.1 Range server feeding mpv from libtorrent4j.
   * When mpv seeks to an un-downloaded byte range, this immediately moves
   * piece deadlines there and waits cleanly for each piece before sending it.
   */
  private class TorrentStreamServer(
    private val handle: TorrentHandle,
    private val file: File,
    private val fileOffset: Long,
    private val fileSize: Long,
    private val pieceLength: Long,
    private val firstPiece: Int,
    private val lastPiece: Int,
    private val mimeType: String,
    private val onError: (String) -> Unit,
  ) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    val url: String
      get() = "http://127.0.0.1:${serverSocket?.localPort ?: 0}/stream"

    fun start() {
      val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
      serverSocket = socket
      running.set(true)
      pool.execute {
        while (running.get() && !socket.isClosed) {
          try {
            val client = socket.accept()
            pool.execute { handleClient(client) }
          } catch (_: Throwable) {
            if (running.get()) break
          }
        }
      }
    }

    fun stop() {
      running.set(false)
      runCatching { serverSocket?.close() }
      serverSocket = null
      pool.shutdownNow()
    }

    private fun handleClient(client: Socket) {
      client.use { socket ->
        socket.tcpNoDelay = true
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val method = parts[0].uppercase(Locale.ROOT)
        var rangeHeader: String? = null
        while (true) {
          val line = reader.readLine() ?: break
          if (line.isEmpty()) break
          if (line.startsWith("Range:", ignoreCase = true)) {
            rangeHeader = line.substringAfter(':').trim()
          }
        }

        val out = socket.getOutputStream()
        if (method != "GET" && method != "HEAD") {
          sendStatus(out, "405 Method Not Allowed", "text/plain", 0L)
          return
        }

        var start = 0L
        var end = fileSize - 1
        var isRange = false
        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
          val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
          val dash = spec.indexOf('-')
          if (dash >= 0) {
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            if (startStr.isNotEmpty()) {
              start = startStr.toLongOrNull() ?: 0L
              end = endStr.toLongOrNull()?.coerceAtMost(fileSize - 1) ?: (fileSize - 1)
            } else if (endStr.isNotEmpty()) {
              val suffix = endStr.toLongOrNull() ?: 0L
              start = (fileSize - suffix).coerceAtLeast(0L)
              end = fileSize - 1
            }
            isRange = true
          }
        }
        if (start >= fileSize || start > end) {
          out.write(
            (
              "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                "Content-Range: bytes */$fileSize\r\n" +
                "Connection: close\r\n\r\n"
              ).toByteArray(),
          )
          out.flush()
          return
        }

        val contentLength = end - start + 1
        val headers = buildString {
          if (isRange) {
            append("HTTP/1.1 206 Partial Content\r\n")
            append("Content-Range: bytes $start-$end/$fileSize\r\n")
          } else {
            append("HTTP/1.1 200 OK\r\n")
          }
          append("Content-Type: $mimeType\r\n")
          append("Accept-Ranges: bytes\r\n")
          append("Content-Length: $contentLength\r\n")
          append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray())
        out.flush()
        if (method == "HEAD") return

        streamRange(out, start, end)
      }
    }

    private fun streamRange(out: OutputStream, start: Long, end: Long) {
      val startPiece = ((fileOffset + start) / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
      prioritizeWindow(handle, startPiece, firstPiece, lastPiece)

      val buf = ByteArray(64 * 1024)
      var pos = start
      var lastPrioritizedPiece = startPiece

      while (pos <= end && running.get()) {
        val piece = ((fileOffset + pos) / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
        if (piece > lastPrioritizedPiece + 1) {
          lastPrioritizedPiece = piece
          prioritizeWindow(handle, piece, firstPiece, lastPiece)
        }
        if (!waitForPiece(piece)) {
          if (running.get()) {
            onError("No peers sending this part of the video yet.")
          }
          return
        }
        if (!file.exists()) {
          if (!waitForFile()) return
        }

        val pieceEndByte = ((piece + 1).toLong() * pieceLength - 1L - fileOffset).coerceAtMost(end)
        val chunkEnd = pieceEndByte.coerceAtLeast(pos)
        try {
          RandomAccessFile(file, "r").use { raf ->
            raf.seek(pos)
            while (pos <= chunkEnd && running.get()) {
              val toRead = minOf(buf.size.toLong(), chunkEnd - pos + 1L).toInt()
              val read = raf.read(buf, 0, toRead)
              if (read <= 0) break
              out.write(buf, 0, read)
              pos += read
            }
          }
          out.flush()
        } catch (_: Throwable) {
          // Client (mpv) closed the socket on seek or stop — normal behavior.
          return
        }
      }
    }

    private fun waitForPiece(piece: Int): Boolean {
      val deadline = System.currentTimeMillis() + PIECE_WAIT_TIMEOUT_MS
      runCatching { handle.setPieceDeadline(piece, 0) }
      while (running.get()) {
        if (!runCatching { handle.isValid }.getOrDefault(false)) return false
        if (runCatching { handle.havePiece(piece) }.getOrDefault(false)) return true
        if (System.currentTimeMillis() >= deadline) return false
        try {
          Thread.sleep(100)
        } catch (_: InterruptedException) {
          return false
        }
      }
      return false
    }

    private fun waitForFile(): Boolean {
      val deadline = System.currentTimeMillis() + 5_000L
      while (running.get() && System.currentTimeMillis() < deadline) {
        if (file.exists()) return true
        try {
          Thread.sleep(50)
        } catch (_: InterruptedException) {
          return false
        }
      }
      return file.exists()
    }

    private fun sendStatus(out: OutputStream, status: String, type: String, length: Long) {
      out.write(
        (
          "HTTP/1.1 $status\r\nContent-Type: $type\r\n" +
            "Content-Length: $length\r\nConnection: close\r\n\r\n"
          ).toByteArray(),
      )
      out.flush()
    }
  }
}
