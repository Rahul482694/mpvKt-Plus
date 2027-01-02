package live.mehiz.mpvkt.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.R
import org.json.JSONArray
import org.json.JSONObject

enum class DownloadStatus { Queued, Downloading, Paused, Completed, Failed }

data class DownloadFormatOption(
  val formatId: String,
  val label: String,
  val height: Int,
  val fps: Int,
  val ext: String,
  val vcodec: String,
  val fileSizeBytes: Long,
)

data class DownloadAudioOption(
  val formatId: String,
  val language: String,
  val label: String,
  val ext: String,
  val abr: Int,
  val fileSizeBytes: Long,
)

data class DownloadSubOption(
  val langCode: String,
  val label: String,
  val isAuto: Boolean,
)

data class DownloadInfo(
  val url: String,
  val title: String,
  val videoFormats: List<DownloadFormatOption>,
  val audioFormats: List<DownloadAudioOption>,
  val subtitles: List<DownloadSubOption>,
)

data class DownloadTask(
  val id: String,
  val url: String,
  val title: String,
  val fileName: String,
  val outputDir: String,
  val formatSelector: String,
  val audioOnly: Boolean,
  val audioExt: String,
  val subtitleLangs: List<String>,
  val status: DownloadStatus,
  val progress: Int = 0,
  val etaSec: Long = -1L,
  val speedText: String = "",
  val outputPath: String? = null,
  val error: String? = null,
  val createdAt: Long = System.currentTimeMillis(),
)

/**
 * In-app yt-dlp downloader (Seal/Hazel style) backed by a foreground service so
 * active downloads survive closing the app. Zero account or API key required.
 */
object MediaDownloader {
  private const val PREFS = "mpvui_downloads"
  private const val KEY_TASKS = "tasks"
  private const val KEY_DEF_HEIGHT = "def_height"
  private const val KEY_DEF_AUDIO_ONLY = "def_audio_only"
  private const val KEY_DEF_AUDIO_EXT = "def_audio_ext"
  private const val KEY_DEF_FOLDER = "def_folder"
  private const val MAX_HISTORY = 100

  private val lock = Any()
  private var loaded = false

  private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
  val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

  fun ensureLoaded(context: Context) {
    synchronized(lock) {
      if (loaded) return
      loaded = true
      val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TASKS, null) ?: return
      runCatching {
        val arr = JSONArray(raw)
        _tasks.value = (0 until arr.length()).mapNotNull { i ->
          val o = arr.optJSONObject(i) ?: return@mapNotNull null
          val status = runCatching { DownloadStatus.valueOf(o.optString("st")) }.getOrDefault(DownloadStatus.Failed)
          val subsArr = o.optJSONArray("subs")
          val subs = if (subsArr != null) (0 until subsArr.length()).mapNotNull { subsArr.optString(it).takeIf(String::isNotBlank) } else emptyList()
          DownloadTask(
            id = o.getString("id"),
            url = o.getString("url"),
            title = o.optString("title"),
            fileName = o.optString("fn"),
            outputDir = o.optString("dir"),
            formatSelector = o.optString("fmt"),
            audioOnly = o.optBoolean("ao"),
            audioExt = o.optString("aext", "m4a"),
            subtitleLangs = subs,
            status = if (status == DownloadStatus.Downloading) DownloadStatus.Paused else status,
            progress = o.optInt("p"),
            outputPath = o.optString("out").ifBlank { null },
            error = o.optString("err").ifBlank { null },
            createdAt = o.optLong("ts"),
          )
        }
      }
    }
  }

  private fun persist(context: Context, list: List<DownloadTask>) {
    _tasks.value = list
    val arr = JSONArray()
    list.take(MAX_HISTORY).forEach { t ->
      arr.put(
        JSONObject()
          .put("id", t.id)
          .put("url", t.url)
          .put("title", t.title)
          .put("fn", t.fileName)
          .put("dir", t.outputDir)
          .put("fmt", t.formatSelector)
          .put("ao", t.audioOnly)
          .put("aext", t.audioExt)
          .put("subs", JSONArray(t.subtitleLangs))
          .put("st", t.status.name)
          .put("p", t.progress)
          .put("out", t.outputPath ?: "")
          .put("err", t.error ?: "")
          .put("ts", t.createdAt),
      )
    }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putString(KEY_TASKS, arr.toString())
      .apply()
  }

  fun defaultFolder(context: Context, audioOnly: Boolean): String {
    val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DEF_FOLDER, null)
    if (!saved.isNullOrBlank()) return saved
    val base = if (audioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
    return File(Environment.getExternalStoragePublicDirectory(base), "MPV UI").absolutePath
  }

  fun saveDefaults(context: Context, height: Int, audioOnly: Boolean, audioExt: String, folder: String) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putInt(KEY_DEF_HEIGHT, height)
      .putBoolean(KEY_DEF_AUDIO_ONLY, audioOnly)
      .putString(KEY_DEF_AUDIO_EXT, audioExt)
      .putString(KEY_DEF_FOLDER, folder)
      .apply()
  }

  fun defaultHeight(context: Context): Int =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DEF_HEIGHT, 1080)

  fun defaultAudioOnly(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DEF_AUDIO_ONLY, false)

  fun defaultAudioExt(context: Context): String =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DEF_AUDIO_EXT, "m4a") ?: "m4a"

  /** Fetches available video heights, audio languages, and subtitles for [url] via yt-dlp -J. */
  suspend fun inspectFormats(context: Context, url: String): DownloadInfo = withContext(Dispatchers.IO) {
    YoutubeDL.getInstance().init(context.applicationContext)
    val req = YoutubeDLRequest(url).apply {
      addOption("-J")
      addOption("--no-playlist")
      addOption("--no-warnings")
      addOption("--no-check-formats")
    }
    val res = YoutubeDL.getInstance().execute(req, "inspect-${System.nanoTime()}")
    val raw = res.out?.trim().orEmpty()
    if (raw.isEmpty()) error(res.err?.lineSequence()?.lastOrNull() ?: "No format information returned.")
    val json = JSONObject(raw)
    val title = json.optString("title").ifBlank { "Video" }

    val formats = json.optJSONArray("formats") ?: JSONArray()
    val videoMap = linkedMapOf<Int, DownloadFormatOption>()
    val audioList = mutableListOf<DownloadAudioOption>()

    for (i in 0 until formats.length()) {
      val f = formats.optJSONObject(i) ?: continue
      val id = f.optString("format_id").takeIf(String::isNotBlank) ?: continue
      val vcodec = f.optString("vcodec", "none")
      val acodec = f.optString("acodec", "none")
      val ext = f.optString("ext", "mp4")
      val size = f.optLong("filesize").takeIf { it > 0 } ?: f.optLong("filesize_approx")

      if (vcodec != "none") {
        val height = f.optInt("height")
        if (height > 0) {
          val fps = f.optInt("fps")
          val existing = videoMap[height]
          val shortCodec = vcodec.substringBefore(".")
          val opt = DownloadFormatOption(
            formatId = id,
            label = buildString {
              append("${height}p")
              if (fps > 30) append(" ${fps}fps")
              append(" · $ext · $shortCodec")
              if (size > 0) append(" · ${formatBytes(size)}")
            },
            height = height,
            fps = fps,
            ext = ext,
            vcodec = shortCodec,
            fileSizeBytes = size,
          )
          // Prefer MP4/H.264/VP9 or larger known filesize per height.
          if (existing == null || (existing.fileSizeBytes == 0L && size > 0L) || (ext == "mp4" && existing.ext != "mp4")) {
            videoMap[height] = opt
          }
        }
      } else if (acodec != "none") {
        val lang = f.optString("language").ifBlank { "default" }
        val note = f.optString("format_note")
        val abr = f.optInt("abr")
        val label = buildString {
          val langDisplay = if (lang == "default") "Original" else Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang }
          append(langDisplay)
          if (note.isNotBlank() && !note.contains(langDisplay, true)) append(" ($note)")
          if (abr > 0) append(" · ${abr}kbps")
          append(" · $ext")
        }
        audioList += DownloadAudioOption(id, lang, label, ext, abr, size)
      }
    }

    val subs = mutableListOf<DownloadSubOption>()
    json.optJSONObject("subtitles")?.let { obj ->
      obj.keys().forEach { lang ->
        val name = Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang }
        subs += DownloadSubOption(lang, name, isAuto = false)
      }
    }
    json.optJSONObject("automatic_captions")?.let { obj ->
      listOf("en", "hi", "es", "fr", "de", "ja", "ru", "zh-Hans").filter { obj.has(it) }.forEach { lang ->
        if (subs.none { it.langCode == lang }) {
          val name = Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang }
          subs += DownloadSubOption(lang, "$name (auto)", isAuto = true)
        }
      }
    }

    val sortedVideos = videoMap.values.sortedByDescending { it.height }
    val sortedAudio = audioList
      .distinctBy { "${it.language}:${it.ext}:${it.abr / 32}" }
      .sortedByDescending { it.abr }
    DownloadInfo(
      url = url,
      title = title,
      videoFormats = sortedVideos,
      audioFormats = sortedAudio.take(20),
      subtitles = subs.take(20),
    )
  }

  fun enqueue(context: Context, task: DownloadTask) {
    ensureLoaded(context)
    synchronized(lock) {
      persist(context, listOf(task) + _tasks.value.filterNot { it.id == task.id })
    }
    startServiceAction(context, DownloadService.ACTION_START, task.id)
  }

  fun pause(context: Context, id: String) = startServiceAction(context, DownloadService.ACTION_PAUSE, id)
  fun resume(context: Context, id: String) = startServiceAction(context, DownloadService.ACTION_RESUME, id)
  fun cancel(context: Context, id: String) = startServiceAction(context, DownloadService.ACTION_CANCEL, id)

  fun remove(context: Context, id: String) {
    ensureLoaded(context)
    cancel(context, id)
    synchronized(lock) {
      persist(context, _tasks.value.filterNot { it.id == id })
    }
  }

  internal fun updateTask(context: Context, id: String, transform: (DownloadTask) -> DownloadTask) {
    synchronized(lock) {
      persist(context, _tasks.value.map { if (it.id == id) transform(it) else it })
    }
  }

  private fun startServiceAction(context: Context, action: String, id: String) {
    val intent = Intent(context, DownloadService::class.java).apply {
      this.action = action
      putExtra(DownloadService.EXTRA_TASK_ID, id)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && action in setOf(DownloadService.ACTION_START, DownloadService.ACTION_RESUME)) {
      context.startForegroundService(intent)
    } else {
      context.startService(intent)
    }
  }

  fun sanitizeFileName(raw: String): String =
    raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(120).ifBlank { "video_${System.currentTimeMillis()}" }

  fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
  }

  fun newTaskId(): String = UUID.randomUUID().toString()
}

/** Foreground service running yt-dlp downloads reliably even after closing the app. */
class DownloadService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val activeJobs = ConcurrentHashMap<String, Job>()

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    MediaDownloader.ensureLoaded(this)
    createChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val action = intent?.action ?: return START_NOT_STICKY
    val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
    when (action) {
      ACTION_START, ACTION_RESUME -> startDownload(taskId)
      ACTION_PAUSE -> pauseDownload(taskId)
      ACTION_CANCEL -> cancelDownload(taskId)
    }
    return START_NOT_STICKY
  }

  private fun startDownload(taskId: String) {
    val task = MediaDownloader.tasks.value.firstOrNull { it.id == taskId } ?: return
    if (activeJobs.containsKey(taskId)) return

    startForegroundSafe(buildNotification(task.title, "Starting…", 0, taskId))
    MediaDownloader.updateTask(this, taskId) {
      it.copy(status = DownloadStatus.Downloading, error = null)
    }

    val job = scope.launch {
      try {
        YoutubeDL.getInstance().init(applicationContext)
        val outDir = File(task.outputDir).apply { mkdirs() }
        val safeName = MediaDownloader.sanitizeFileName(task.fileName)
        val req = YoutubeDLRequest(task.url).apply {
          addOption("--no-playlist")
          addOption("--newline")
          addOption("--continue")
          addOption("--retries", "3")
          addOption("--embed-metadata")
          addOption("-o", File(outDir, "$safeName.%(ext)s").absolutePath)
          if (task.audioOnly) {
            addOption("-f", task.formatSelector.ifBlank { "bestaudio/best" })
            addOption("-x")
            addOption("--audio-format", task.audioExt.ifBlank { "m4a" })
          } else {
            addOption("-f", task.formatSelector.ifBlank { "bestvideo+bestaudio/best" })
            addOption("--merge-output-format", "mkv")
          }
          if (task.subtitleLangs.isNotEmpty()) {
            addOption("--write-subs")
            addOption("--write-auto-subs")
            addOption("--sub-langs", task.subtitleLangs.joinToString(","))
            addOption("--convert-subs", "srt")
          }
        }
        val nm = getSystemService(NotificationManager::class.java)
        YoutubeDL.getInstance().execute(req, taskId) { progress, eta, line ->
          val pct = progress.toInt().coerceIn(0, 100)
          val speedMatch = Regex("""at\s+([^\s]+)""").find(line)?.groupValues?.getOrNull(1).orEmpty()
          MediaDownloader.updateTask(this@DownloadService, taskId) {
            it.copy(status = DownloadStatus.Downloading, progress = pct, etaSec = eta, speedText = speedMatch)
          }
          nm.notify(
            notifId(taskId),
            buildNotification(task.title, if (speedMatch.isNotBlank()) "$pct% · $speedMatch" else "$pct%", pct, taskId),
          )
        }
        val downloaded = outDir.listFiles()
          ?.filter { it.isFile && it.name.startsWith(safeName) && !it.name.endsWith(".part") }
          ?.maxByOrNull { it.lastModified() }
        if (downloaded != null) {
          MediaScannerConnection.scanFile(this@DownloadService, arrayOf(downloaded.absolutePath), null, null)
        }
        MediaDownloader.updateTask(this@DownloadService, taskId) {
          it.copy(
            status = DownloadStatus.Completed,
            progress = 100,
            outputPath = downloaded?.absolutePath,
            speedText = "",
            etaSec = -1L,
          )
        }
        nm.notify(notifId(taskId), buildDoneNotification(task.title, "Download complete"))
      } catch (_: CancellationException) {
        // Paused or cancelled cleanly.
      } catch (t: Throwable) {
        MediaDownloader.updateTask(this@DownloadService, taskId) {
          it.copy(status = DownloadStatus.Failed, error = t.message?.take(200) ?: "Download failed")
        }
        getSystemService(NotificationManager::class.java)
          .notify(notifId(taskId), buildDoneNotification(task.title, "Download failed"))
      } finally {
        activeJobs.remove(taskId)
        if (activeJobs.isEmpty()) {
          ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_DETACH)
          stopSelf()
        }
      }
    }
    activeJobs[taskId] = job
  }

  private fun pauseDownload(taskId: String) {
    YoutubeDL.getInstance().destroyProcessById(taskId)
    activeJobs.remove(taskId)?.cancel()
    MediaDownloader.updateTask(this, taskId) {
      it.copy(status = DownloadStatus.Paused, speedText = "")
    }
    if (activeJobs.isEmpty()) {
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun cancelDownload(taskId: String) {
    YoutubeDL.getInstance().destroyProcessById(taskId)
    activeJobs.remove(taskId)?.cancel()
    MediaDownloader.updateTask(this, taskId) {
      it.copy(status = DownloadStatus.Failed, error = "Cancelled", speedText = "")
    }
    getSystemService(NotificationManager::class.java).cancel(notifId(taskId))
    if (activeJobs.isEmpty()) {
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun startForegroundSafe(notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      ServiceCompat.startForeground(this, FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else {
      startForeground(FOREGROUND_ID, notification)
    }
  }

  private fun createChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHANNEL_ID, "Media downloads", NotificationManager.IMPORTANCE_LOW)
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun actionIntent(action: String, taskId: String, reqCode: Int): PendingIntent =
    PendingIntent.getService(
      this,
      reqCode,
      Intent(this, DownloadService::class.java).setAction(action).putExtra(EXTRA_TASK_ID, taskId),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  private fun buildNotification(title: String, text: String, progress: Int, taskId: String): Notification =
    NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle(title)
      .setContentText(text)
      .setSmallIcon(R.drawable.ic_launcher_foreground_monochrome)
      .setProgress(100, progress, progress == 0)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(0, "Pause", actionIntent(ACTION_PAUSE, taskId, taskId.hashCode()))
      .addAction(0, "Cancel", actionIntent(ACTION_CANCEL, taskId, taskId.hashCode() + 1))
      .build()

  private fun buildDoneNotification(title: String, text: String): Notification =
    NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle(title)
      .setContentText(text)
      .setSmallIcon(R.drawable.ic_launcher_foreground_monochrome)
      .setAutoCancel(true)
      .build()

  private fun notifId(taskId: String) = 4000 + (taskId.hashCode() and 0x7FFF)

  companion object {
    const val CHANNEL_ID = "mpvui_downloads"
    const val FOREGROUND_ID = 3999
    const val EXTRA_TASK_ID = "task_id"
    const val ACTION_START = "live.mehiz.mpvkt.download.START"
    const val ACTION_PAUSE = "live.mehiz.mpvkt.download.PAUSE"
    const val ACTION_RESUME = "live.mehiz.mpvkt.download.RESUME"
    const val ACTION_CANCEL = "live.mehiz.mpvkt.download.CANCEL"
  }
}
