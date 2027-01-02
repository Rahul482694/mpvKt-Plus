package live.mehiz.mpvkt.ui.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.text.isDigitsOnly
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.session.MediaButtonReceiver
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.prop
import `is`.xyz.mpv.propFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.entities.CustomButtonEntity
import live.mehiz.mpvkt.database.entities.PlaybackStateEntity
import live.mehiz.mpvkt.ui.home.HomeScreen
import live.mehiz.mpvkt.ui.home.NetworkHistory
import live.mehiz.mpvkt.ui.home.YtDlpResolver
import live.mehiz.mpvkt.ui.home.backgroundCacheEnabled
import live.mehiz.mpvkt.ui.home.backgroundCacheMb
import live.mehiz.mpvkt.ui.home.forgetStream
import live.mehiz.mpvkt.ui.home.maxHeight
import live.mehiz.mpvkt.ui.home.needsYtDlp
import live.mehiz.mpvkt.ui.player.controls.components.panels.toColorHexString
import live.mehiz.mpvkt.ui.player.manager.PlayerManager
import java.io.File
import kotlin.math.roundToInt

@Suppress("TooManyFunctions", "LargeClass")
class MediaPlaybackService : MediaBrowserServiceCompat() {
  companion object {
    private const val NOTIFICATION_ID = 69420
    private const val NOT_STARTED = -1
    private const val NOTIFICATION_CHANNEL_ID = "mpvkt_playback_channel"

    const val ACTION_PLAY = "live.mehiz.mpvkt.action.PLAY"
    const val ACTION_PAUSE = "live.mehiz.mpvkt.action.PAUSE"
    const val ACTION_STOP = "live.mehiz.mpvkt.action.STOP"
    const val ACTION_SKIP_FORWARD = "live.mehiz.mpvkt.action.SKIP_FORWARD"
    const val ACTION_SKIP_BACKWARD = "live.mehiz.mpvkt.action.SKIP_BACKWARD"
  }

  inner class MediaPlaybackBinder : Binder() {
    val service: MediaPlaybackService get() = this@MediaPlaybackService
  }

  private val playerPreferences = App.graph.playerPreferences
  private val gesturePreferences = App.graph.gesturePreferences
  private val audioPreferences = App.graph.audioPreferences
  private val subtitlesPreferences = App.graph.subtitlesPreferences
  private val decoderPreferences = App.graph.decoderPreferences
  private val advancedPreferences = App.graph.advancedPreferences
  private val playbackStateRepository = App.graph.playbackStateRepository
  private val fileManager = App.graph.fileManager

  private val binder = MediaPlaybackBinder()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  // not tied to [scope], a state save started right before onDestroy must still finish
  private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  lateinit var mpv: MPV
    private set

  lateinit var playerManager: PlayerManager
    private set

  private val _closeRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

  /** Emits when playback was stopped from outside the activity (notification, media session). */
  val closeRequests = _closeRequests.asSharedFlow()

  private val _loadFailedState = kotlinx.coroutines.flow.MutableStateFlow(false)
  val loadFailedState: kotlinx.coroutines.flow.StateFlow<Boolean> = _loadFailedState

  var fileName = ""
    private set
  private var originalUrl: String? = null
  private var fileLoaded = false
  private var fileStarting = false
  private var defaultUserAgent = ""
  private var defaultHeaders = ""
  private var playIntent: Intent? = null
  private var pendingFile: String? = null
  private var hasSurface = false
  private var savedVid: String? = null
  private var voInUse = "gpu"
  private var isForeground = false
  private var isStopping = false
  @Volatile private var isRestoringState = false
  @Volatile private var userModifiedTracks = false
  private var saveDebounceJob: Job? = null
  private var preloadedAudioUrl: String? = null

  /** False after Android restarted the service and nothing was loaded again. */
  val hasMedia: Boolean get() = playIntent != null

  /** True for http(s) streams (incl. resolved page links), not local files. */
  val isNetworkStream: Boolean
    get() = originalUrl != null ||
      playIntent?.dataString?.startsWith("http") == true

  val backgroundCacheOn: Boolean get() = backgroundCacheEnabled(this)

  private var paused: Boolean
    get() = mpv.prop["pause"] ?: true
    set(value) {
      mpv.prop("pause", value)
    }

  private val mediaTitle: String? get() = mpv.prop["media-title"]
  private val mediaArtist: String? get() = mpv.prop["metadata/artist"]
  private val durationMs: Long get() = (mpv.getPropertyLong("duration") ?: 0L) * 1000L
  private var positionMs: Long
    get() = (mpv.prop["time-pos"] ?: 0L) * 1000L
    set(value) {
      val clamped = if (durationMs > 0L) value.coerceIn(0L, durationMs) else value.coerceAtLeast(0L)
      mpv.command("seek", (clamped / 1000f).toString(), "absolute")
    }

  private lateinit var mediaSession: MediaSessionCompat
  private var mediaThumbnail: Bitmap? = null

  private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
  private var audioFocusRequest: AudioFocusRequestCompat? = null
  private var restoreAudioFocus: () -> Unit = {}

  private val noisyReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) paused = true
    }
  }

  private fun isShutdown() = isStopping || !mpv.isInitialized

  override fun onCreate() {
    super.onCreate()
    setupMPV()
    setupMediaSession()
    createNotificationChannel()
    ContextCompat.registerReceiver(
      this,
      noisyReceiver,
      IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )

    mpv.propFlow<Boolean>("pause")
      .onEach {
        updatePlaybackState()
        updateNotification()
      }
      .launchIn(scope)
    merge(mpv.propFlow<String>("media-title"), mpv.propFlow<String>("metadata/artist"))
      .onEach {
        updateMediaSessionMetadata()
        updateNotification()
      }
      .launchIn(scope)
    merge(mpv.propFlow<Long>("time-pos"), mpv.propFlow<Long>("duration"))
      .onEach { updatePlaybackState() }
      .launchIn(scope)
    merge(
      mpv.propFlow<String>("sid").drop(1),
      mpv.propFlow<String>("secondary-sid").drop(1),
      mpv.propFlow<String>("aid").drop(1),
      mpv.propFlow<Double>("sub-delay").drop(1),
      mpv.propFlow<Double>("secondary-sub-delay").drop(1),
      mpv.propFlow<Double>("sub-speed").drop(1),
      mpv.propFlow<Double>("audio-delay").drop(1),
      mpv.propFlow<Double>("speed").drop(1),
    )
      .onEach { scheduleSaveState() }
      .launchIn(scope)
    mpv.eventFlow
      .onEach { (eventId, _) ->
        when (eventId) {
          MPV.mpvEvent.MPV_EVENT_START_FILE -> fileStarting = true
          MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
            fileStarting = false
            onFileLoaded()
          }
          // ended without ever loading: it could not be played
          MPV.mpvEvent.MPV_EVENT_END_FILE -> if (fileStarting) {
            fileStarting = false
            onLoadFailed()
          }
          else -> Unit
        }
      }
      .launchIn(scope)
  }

  override fun onBind(intent: Intent): IBinder =
    if (intent.action == SERVICE_INTERFACE) super.onBind(intent)!! else binder

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    MediaButtonReceiver.handleIntent(mediaSession, intent)
    when (intent?.action) {
      ACTION_PLAY -> paused = false
      ACTION_PAUSE -> paused = true
      ACTION_STOP -> stopPlayback(fromOutside = true)
      ACTION_SKIP_FORWARD -> seekBy(1)
      ACTION_SKIP_BACKWARD -> seekBy(-1)
    }
    return START_NOT_STICKY
  }

  // swiped away from recents while nothing plays in the background: nobody can reach us anymore
  override fun onTaskRemoved(rootIntent: Intent?) {
    if (!isForeground) stopPlayback(fromOutside = true)
    super.onTaskRemoved(rootIntent)
  }

  override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: android.os.Bundle?) =
    BrowserRoot("root_id", null)

  override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
    result.sendResult(mutableListOf())
  }

  override fun onDestroy() {
    isStopping = true
    saveDebounceJob?.cancel()
    scope.cancel()
    ioScope.cancel()
    runCatching { unregisterReceiver(noisyReceiver) }
    live.mehiz.mpvkt.torrent.TorrentStreamEngine.stopStream(deleteFiles = true)
    live.mehiz.mpvkt.privatefolder.PrivateVault.stopPlaybackProxy()
    mediaSession.release()
    abandonAudioFocus()
    playerManager.thumbnailer.close {
      runCatching { mpv.close() }
    }
    super.onDestroy()
  }

  // playback
  fun play(intent: Intent) {
    val path = getPlayableUri(intent) ?: return
    if (!intent.getBooleanExtra(HomeScreen.EXTRA_IS_TORRENT, false)) {
      live.mehiz.mpvkt.torrent.TorrentStreamEngine.stopStream(deleteFiles = true)
    }
    if (!intent.getBooleanExtra(HomeScreen.EXTRA_IS_PRIVATE, false)) {
      live.mehiz.mpvkt.privatefolder.PrivateVault.stopPlaybackProxy()
    }
    playerManager.video.clearAbLoop()
    saveDebounceJob?.cancel()
    if (fileName.isNotBlank()) saveState()
    fileLoaded = false
    _loadFailedState.value = false
    originalUrl = intent.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)
    mediaThumbnail = null
    preloadedAudioUrl = null
    userModifiedTracks = false
    playIntent = intent
    restoreAudioFocus = {}
    playerManager.thumbnailer.sourceUri = intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM)
    playerManager.wyzie.onNewVideo(intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM))
    // headers and the separate audio track must be in place before mpv opens the stream
    applyStreamOptions(intent)
    if (hasSurface) {
      mpv.command("loadfile", path)
    } else {
      pendingFile?.takeIf { it.startsWith("fdclose://") }?.let { prev ->
        prev.removePrefix("fdclose://").toIntOrNull()?.let { fd ->
          runCatching { android.os.ParcelFileDescriptor.adoptFd(fd).close() }
        }
      }
      pendingFile = path
    }
    // Quality switch while paused stays paused at the same position.
    paused = intent.getBooleanExtra(HomeScreen.EXTRA_START_PAUSED, false)
    requestAudioFocus()
    mediaSession.isActive = true
  }

  fun stopPlayback(fromOutside: Boolean = false) {
    if (isStopping) return
    isStopping = true
    saveState()
    live.mehiz.mpvkt.torrent.TorrentStreamEngine.stopStream(deleteFiles = true)
    live.mehiz.mpvkt.privatefolder.PrivateVault.stopPlaybackProxy()
    mediaSession.isActive = false
    if (fromOutside) _closeRequests.tryEmit(Unit)
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  fun enterBackground() {
    if (isForeground || isStopping) return
    try {
      mediaThumbnail = runCatching { mpv.grabThumbnail(1080) }.getOrNull()
      updateMediaSessionMetadata()
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        createNotification(),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
      )
      isForeground = true
    } catch (e: Exception) {
      Log.w(TAG, "enterBackground failed: ${e.message}")
    }
  }

  fun exitBackground() {
    if (!isForeground) return
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    isForeground = false
  }

  private fun seekBy(direction: Int) {
    positionMs += direction * gesturePreferences.doubleTapToSeekDuration.get() * 1000L
  }

  fun attachSurface(surface: Surface) {
    hasSurface = true
    mpv.attachSurface(surface)
    mpv.setOptionString("force-window", "yes")
    mpv.setPropertyString("vo", voInUse)
    savedVid?.let { mpv.setPropertyString("vid", it) }
    savedVid = null
    pendingFile?.let { mpv.command("loadfile", it) }
    pendingFile = null
  }

  fun resizeSurface(width: Int, height: Int) {
    mpv.setPropertyString("android-surface-size", "${width}x$height")
  }

  fun detachSurface() {
    // just to be safe
    savedVid = mpv.getPropertyString("vid")
    mpv.setPropertyString("vid", "no")
    hasSurface = false
    mpv.setPropertyString("vo", "null")
    mpv.setPropertyString("force-window", "no")
    mpv.detachSurface()
  }

  // mpv setup

  private fun setupMPV() {
    Utils.copyAssets(this)
    copyMPVScripts()
    copyMPVConfigFiles()
    // fonts can be lazily loaded
    ioScope.launch {
      copyMPVFonts()
      live.mehiz.mpvkt.formats.ExtraFormatPacks.syncIntoMpvCache(this@MediaPlaybackService)
    }

    mpv = MPV(this)
    val configDir = filesDir.path
    mpv.setConfigDir(configDir)
    mpv.setCacheDir(cacheDir.path)
    File(configDir, "input.conf").takeIf { it.exists() }?.let { mpv.command("load-input-conf", it.path) }
    initOptions()
    postInitOptions()
    // could mess up VO init before a surface is attached
    mpv.setOptionString("force-window", "no")
    audioPreferences.audioChannels.get().let { mpv.setPropertyString(it.property, it.value) }
    // loaded last so mpv.conf overrides the app's settings
    File(configDir, "mpv.conf").takeIf { it.exists() }?.let { mpv.command("load-config-file", it.path) }
    defaultUserAgent = mpv.getPropertyString("user-agent") ?: ""
    defaultHeaders = mpv.getPropertyString("http-header-fields") ?: ""
    playerManager = PlayerManager(mpv, this, App.graph, scope)
  }

  private fun initOptions() {
    voInUse = if (decoderPreferences.gpuNext.get()) "gpu-next" else "gpu"
    mpv.setOptionString("vo", voInUse)
    mpv.setOptionString("profile", "fast")
    mpv.setOptionString("hwdec", if (decoderPreferences.tryHWDecoding.get()) "auto" else "no")

    if (decoderPreferences.useYUV420P.get()) mpv.setOptionString("vf", "format=yuv420p")

    mpv.setOptionString("msg-level", "all=" + if (advancedPreferences.verboseLogging.get()) "v" else "warn")

    mpv.setPropertyBoolean("keep-open", true)
    mpv.setPropertyBoolean("input-default-bindings", true)

    mpv.setOptionString("tls-verify", "yes")
    mpv.setOptionString("tls-ca-file", "${filesDir.path}/cacert.pem")

    // Limit RAM demuxer cache since the defaults are too high for mobile
    // devices (A7 has 4 GB); the disk cache below does the heavy lifting.
    val cacheMegs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64 else 32
    mpv.setOptionString("demuxer-max-bytes", "${cacheMegs * 1024 * 1024}")
    mpv.setOptionString("demuxer-max-back-bytes", "${cacheMegs * 1024 * 1024}")

    // Fast-start options for direct links and remote streams: play as soon as
    // the first frames arrive without waiting for a 5 MB probe or 5 s analyze.
    mpv.setOptionString("demuxer-lavf-probesize", "1048576")
    mpv.setOptionString("demuxer-lavf-analyzeduration", "1.0")
    mpv.setOptionString("cache-pause-initial", "no")
    mpv.setOptionString("cache-pause-wait", "0.5")
    mpv.setOptionString("audio-wait-open", "0")
    mpv.setOptionString("network-timeout", "15")
    mpv.setOptionString("demuxer-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=2")

    // Background caching for network streams: keep fetching ahead while
    // paused or backgrounded, on disk, so jumping forward inside the
    // cached range is instant and does not re-fetch. Local files and the
    // loopback torrent proxy are unaffected. Pruning runs asynchronously on
    // ioScope so it never delays startup.
    if (backgroundCacheEnabled(this)) {
      val streamCacheDir = java.io.File(cacheDir, "mpv-stream-cache")
      val maxMb = backgroundCacheMb(this)
      ioScope.launch {
        streamCacheDir.mkdirs()
        pruneStreamCache(streamCacheDir, maxMb)
      }
      mpv.setOptionString("cache", "yes")
      mpv.setOptionString("cache-on-disk", "yes")
      mpv.setOptionString("cache-dir", streamCacheDir.path)
      mpv.setOptionString("demuxer-readahead-secs", "3600")
      mpv.setOptionString("cache-secs", "3600")
    }

    val screenshotDir = android.os.Environment.getExternalStoragePublicDirectory(
      android.os.Environment.DIRECTORY_PICTURES,
    )
    screenshotDir.mkdirs()
    mpv.setOptionString("screenshot-directory", screenshotDir.path)

    VideoFilters.entries.forEach {
      mpv.setOptionString(it.mpvProperty, it.preference(decoderPreferences).get().toString())
    }

    mpv.setOptionString("speed", playerPreferences.defaultSpeed.get().toString())
    // workaround for <https://github.com/mpv-player/mpv/issues/14651>
    mpv.setOptionString("vd-lavc-film-grain", "cpu")

    setupSubtitlesOptions()
    setupAudioOptions()
  }

  private fun postInitOptions() {
    when (decoderPreferences.debanding.get()) {
      Debanding.None -> {}
      Debanding.CPU -> mpv.command("vf", "add", "@deband:gradfun=radius=12")
      Debanding.GPU -> mpv.setOptionString("deband", "yes")
    }

    advancedPreferences.enabledStatisticsPage.get().let {
      if (it >= 2) {
        mpv.command("script-binding", "stats/display-stats-toggle")
        mpv.command("script-binding", "stats/display-page-$it")
      }
    }
  }

  private fun setupAudioOptions() {
    mpv.setOptionString("alang", audioPreferences.preferredLanguages.get())
    mpv.setOptionString("audio-delay", (audioPreferences.defaultAudioDelay.get() / 1000.0).toString())
    mpv.setOptionString("audio-pitch-correction", audioPreferences.audioPitchCorrection.get().toString())
    mpv.setOptionString("volume-max", (audioPreferences.volumeBoostCap.get() + 100).toString())
  }

  /** Keeps the on-disk stream cache under [maxMb], oldest files first. */
  private fun pruneStreamCache(dir: java.io.File, maxMb: Int) {
    try {
      val files = dir.walkTopDown().filter { it.isFile }
        .sortedBy { it.lastModified() }.toList()
      var total = files.sumOf { it.length() }
      val cap = maxMb.toLong() * 1024 * 1024
      for (file in files) {
        if (total <= cap) break
        val size = file.length()
        if (file.delete()) total -= size
      }
    } catch (_: Exception) {
      // Cache pruning is best-effort.
    }
  }

  private fun setupSubtitlesOptions() {
    mpv.setOptionString("slang", subtitlesPreferences.preferredLanguages.get())

    mpv.setOptionString("sub-fonts-dir", cacheDir.path + "/fonts/")
    mpv.setOptionString("sub-delay", (subtitlesPreferences.defaultSubDelay.get() / 1000.0).toString())
    mpv.setOptionString("sub-speed", subtitlesPreferences.defaultSubSpeed.get().toString())
    mpv.setOptionString(
      "secondary-sub-delay",
      (subtitlesPreferences.defaultSecondarySubDelay.get() / 1000.0).toString(),
    )

    mpv.setOptionString("sub-font", subtitlesPreferences.font.get())
    if (subtitlesPreferences.overrideAssSubs.get()) {
      mpv.setOptionString("sub-ass-override", "force")
      mpv.setOptionString("sub-ass-justify", "yes")
    }
    mpv.setOptionString("sub-font-size", subtitlesPreferences.fontSize.get().toString())
    mpv.setOptionString("sub-bold", if (subtitlesPreferences.bold.get()) "yes" else "no")
    mpv.setOptionString("sub-italic", if (subtitlesPreferences.italic.get()) "yes" else "no")
    mpv.setOptionString("sub-justify", subtitlesPreferences.justification.get().value)
    mpv.setOptionString("sub-color", subtitlesPreferences.textColor.get().toColorHexString())
    mpv.setOptionString("sub-back-color", subtitlesPreferences.backgroundColor.get().toColorHexString())
    mpv.setOptionString("sub-border-color", subtitlesPreferences.borderColor.get().toColorHexString())
    mpv.setOptionString("sub-border-size", subtitlesPreferences.borderSize.get().toString())
    mpv.setOptionString("sub-border-style", subtitlesPreferences.borderStyle.get().value)
    mpv.setOptionString("sub-shadow-offset", subtitlesPreferences.shadowOffset.get().toString())
    mpv.setOptionString("sub-pos", subtitlesPreferences.subPos.get().toString())
    mpv.setOptionString("sub-scale", subtitlesPreferences.subScale.get().toString())
  }

  private fun copyMPVConfigFiles() {
    val applicationPath = filesDir.path
    try {
      val mpvConf = fileManager.fromUri(advancedPreferences.mpvConfStorageUri.get().toUri())
        ?: error("User hasn't set any mpvConfig directory")
      if (!fileManager.exists(mpvConf)) error("Couldn't access mpv configuration directory")
      fileManager.copyDirectoryWithContent(mpvConf, fileManager.fromPath(applicationPath), true)
    } catch (e: Exception) {
      File("$applicationPath/mpv.conf")
        .also { if (!it.exists()) it.createNewFile() }
        .writeText(advancedPreferences.mpvConf.get())
      File("$applicationPath/input.conf")
        .also { if (!it.exists()) it.createNewFile() }
        .writeText(advancedPreferences.inputConf.get())
      Log.e(TAG, "Couldn't copy mpv configuration files: ${e.message}")
    }
  }

  private fun copyMPVScripts() {
    val scriptsDir = fileManager.createDir(fileManager.fromPath(filesDir.path), "scripts")!!
    fileManager.deleteContent(scriptsDir)
    File("$scriptsDir/mpvkt.lua")
      .also { if (!it.exists()) it.createNewFile() }
      .writeText(assets.open("mpvkt.lua").bufferedReader().use { it.readText() })
  }

  private fun copyMPVFonts() {
    try {
      val cachePath = cacheDir.path
      val fontsDir = fileManager.fromUri(subtitlesPreferences.fontsFolder.get().toUri())
        ?: error("User hasn't set any fonts directory")
      if (!fileManager.exists(fontsDir)) error("Couldn't access fonts directory")

      val destDir = fileManager.fromPath("$cachePath/fonts")
      if (!fileManager.exists(destDir)) fileManager.createDir(fileManager.fromPath(cachePath), "fonts")

      if (fileManager.findFile(destDir, "subfont.ttf") == null) {
        resources.assets.open("subfont.ttf").use { input ->
          File("$cachePath/fonts/subfont.ttf").outputStream().use { output ->
            input.copyTo(output)
          }
        }
      }

      fileManager.copyDirectoryWithContent(fontsDir, destDir, false)
    } catch (e: Exception) {
      Log.e(TAG, "Couldn't copy fonts to application directory: ${e.message}")
    }
  }

  fun setupCustomButtons(buttons: List<CustomButtonEntity>) {
    val scriptsDir = fileManager.createDir(fileManager.fromPath(filesDir.path), "scripts") ?: return

    val customButtonsContent = buildString {
      appendLine("local lua_modules = mp.find_config_file('scripts')")
      appendLine("if lua_modules then")
      appendLine("package.path = package.path .. ';' .. lua_modules .. '/?.lua;' .. lua_modules .. '/?/init.lua'")
      appendLine("end")
      appendLine("local mpvkt = require 'mpvkt'")
      buttons.forEach { button ->
        appendLine("function button${button.id}()")
        appendLine(button.content)
        appendLine("end")
        appendLine("mp.register_script_message('call_button_${button.id}', button${button.id})")
        appendLine("function button${button.id}long()")
        appendLine(button.longPressContent)
        appendLine("end")
        appendLine("mp.register_script_message('call_button_${button.id}_long', button${button.id}long)")
      }
    }

    val file = File("$scriptsDir/custombuttons.lua")
      .also { if (!it.exists()) it.createNewFile() }
    file.writeText(customButtonsContent)
    mpv.command("load-script", file.absolutePath)
  }

  private fun getPlayableUri(intent: Intent): String? {
    val uri = parsePathFromIntent(intent)
    return if (uri?.startsWith("content://") == true) uri.toUri().openContentFd(this) else uri
  }

  private fun parsePathFromIntent(intent: Intent): String? = when (intent.action) {
    Intent.ACTION_VIEW -> intent.data?.resolveUri(this)

    Intent.ACTION_SEND -> {
      if (intent.hasExtra(Intent.EXTRA_STREAM)) {
        intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.resolveUri(this)
      } else {
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
          val uri = it.trim().toUri()
          if (uri.isHierarchical && !uri.isRelative) uri.resolveUri(this) else null
        }
      }
    }

    else -> intent.getStringExtra("uri")
  }

  private fun getFileName(intent: Intent): String {
    intent.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)?.let { return it }
    val uri = if (intent.type == "text/plain") {
      intent.getStringExtra(Intent.EXTRA_TEXT)?.toUri()
    } else {
      (intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM))
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && uri != null) {
      runCatching {
        contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null)?.use { cursor ->
          if (cursor.moveToFirst() && !cursor.isNull(0)) {
            cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
          }
        }
      }
    }
    return uri?.lastPathSegment?.substringAfterLast("/") ?: uri?.path ?: ""
  }

  private fun applyStreamOptions(intent: Intent) {
    mpv.setPropertyString("user-agent", defaultUserAgent)
    mpv.setPropertyString("http-header-fields", defaultHeaders)
    mpv.command("change-list", "audio-files", "clr", "")
    mpv.setPropertyString("force-media-title", intent.getStringExtra("title") ?: "")

    val isTorrent = intent.getBooleanExtra(HomeScreen.EXTRA_IS_TORRENT, false)
    if (isTorrent) {
      mpv.setPropertyString("cache-on-disk", "no")
      mpv.setPropertyString("demuxer-readahead-secs", "15")
      mpv.setPropertyString("cache-secs", "15")
    } else if (backgroundCacheEnabled(this)) {
      mpv.setPropertyString("cache-on-disk", "yes")
      mpv.setPropertyString("demuxer-readahead-secs", "3600")
      mpv.setPropertyString("cache-secs", "3600")
    }

    // Attach the primary audio URL before loadfile so audio starts immediately
    // on frame 1; additional dubs and captions are added after file load.
    val primaryAudio = intent.getStringExtra(HomeScreen.EXTRA_AUDIO_URL)
    val preferredTitle = intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_TITLE)
    val preferredLang = intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_LANG)
    val audioUrls = intent.getStringArrayExtra(HomeScreen.EXTRA_AUDIO_URLS)
    val hasNonPrimaryAudioPref = !audioUrls.isNullOrEmpty() &&
      (!preferredTitle.isNullOrBlank() || !preferredLang.isNullOrBlank())
    if (primaryAudio != null && (audioUrls.isNullOrEmpty() || !hasNonPrimaryAudioPref)) {
      mpv.command("change-list", "audio-files", "append", primaryAudio)
      preloadedAudioUrl = primaryAudio
    }
    intent.getStringArrayExtra("headers")?.toList()?.chunked(2)?.filter { it.size == 2 }?.forEach { (name, value) ->
      if (name.equals("User-Agent", ignoreCase = true)) {
        mpv.setPropertyString("user-agent", value)
      } else {
        mpv.command("change-list", "http-header-fields", "append", "$name: $value")
      }
    }
  }

  private fun onLoadFailed() {
    val intent = playIntent ?: return
    // some streams report an end while they are still opening, so wait and look again
    scope.launch {
      delay(2000)
      if (isShutdown() || playIntent !== intent || fileLoaded || mpv.getPropertyString("idle-active") != "yes") {
        return@launch
      }
      // a cached stream address may have expired, resolve it again next time
      intent.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)?.let { forgetStream(this@MediaPlaybackService, it) }
      _loadFailedState.value = true
      Toast.makeText(this@MediaPlaybackService, R.string.player_load_failed, Toast.LENGTH_LONG).show()
    }
  }

  private fun onFileLoaded() {
    val intent = playIntent ?: return
    fileLoaded = true
    _loadFailedState.value = false
    fileName = getFileName(intent)
    originalUrl = intent.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)
    val hasExplicitPosition = intent.extras?.containsKey("position") == true
    val hasExplicitAudioPref =
      !intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_TITLE).isNullOrBlank() ||
        !intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_LANG).isNullOrBlank()
    setIntentExtras(intent.extras)
    val title = mpv.getPropertyString("media-title")
    if (intent.getStringExtra("title") == null && (title.isNullOrBlank() || title.isDigitsOnly())) {
      mpv.setPropertyString("force-media-title", fileName)
    }
    val name = fileName
    val currentOriginalUrl = originalUrl
    val audioUrls = intent.getStringArrayExtra(HomeScreen.EXTRA_AUDIO_URLS)
    val audioTitles = intent.getStringArrayExtra(HomeScreen.EXTRA_AUDIO_TITLES)
    val audioLangs = intent.getStringArrayExtra(HomeScreen.EXTRA_AUDIO_LANGS)
    val captionUrls = intent.getStringArrayExtra(HomeScreen.EXTRA_CAPTION_URLS)
    val captionTitles = intent.getStringArrayExtra(HomeScreen.EXTRA_CAPTION_TITLES)
    val captionLangs = intent.getStringArrayExtra(HomeScreen.EXTRA_CAPTION_LANGS)
    val preferred = intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_LANG)
    val preferredTitle = intent.getStringExtra(HomeScreen.EXTRA_PREFERRED_AUDIO_TITLE)
    val alreadyLoadedAudio = preloadedAudioUrl
    val hasIntentSubs = intent.extras?.containsKey("subs") == true
    ioScope.launch {
      // Step A: immediately restore position, speed, delays, and any embedded tracks.
      val savedState = loadVideoPlaybackState(
        mediaTitle = name,
        expectedIntent = intent,
        restorePosition = !hasExplicitPosition,
        restoreAudio = !hasExplicitAudioPref,
      )
      if (isShutdown() || playIntent !== intent) return@launch

      // Step B: load extra audio/caption tracks & Wyzie subtitles AFTER playback started.
      var addedExternalTracks = false
      if (!audioUrls.isNullOrEmpty()) {
        val selectIndex = if (hasExplicitAudioPref) {
          audioTitles?.indexOfFirst { it == preferredTitle }
            ?.takeIf { it >= 0 }
            ?: audioLangs?.indexOfFirst { it == preferred }?.takeIf { it >= 0 }
            ?: 0
        } else {
          0
        }
        audioUrls.forEachIndexed { index, url ->
          if (isShutdown() || playIntent !== intent) return@launch
          if (url == alreadyLoadedAudio) return@forEachIndexed
          val shouldSelect = alreadyLoadedAudio == null && index == selectIndex &&
            (hasExplicitAudioPref || (savedState?.aid ?: -1) <= 0)
          mpv.command(
            "audio-add",
            url,
            if (shouldSelect) "select" else "auto",
            audioTitles?.getOrNull(index).orEmpty(),
            audioLangs?.getOrNull(index).orEmpty(),
          )
          addedExternalTracks = true
        }
      }
      if (!captionUrls.isNullOrEmpty()) {
        captionUrls.forEachIndexed { index, url ->
          if (isShutdown() || playIntent !== intent) return@launch
          mpv.command(
            "sub-add",
            url,
            "auto",
            captionTitles?.getOrNull(index).orEmpty(),
            captionLangs?.getOrNull(index).orEmpty(),
          )
          addedExternalTracks = true
        }
      }
      // Deferred enrichment: if a fast-start network stream had no tracks attached yet,
      // fetch captions & dubs in the background without ever blocking the first frame.
      if (currentOriginalUrl != null && needsYtDlp(currentOriginalUrl) &&
        audioUrls.isNullOrEmpty() && captionUrls.isNullOrEmpty()
      ) {
        val enriched = YtDlpResolver().fetchMissingTracks(
          this@MediaPlaybackService,
          currentOriginalUrl,
          maxHeight(this@MediaPlaybackService),
        )
        if (enriched != null && !isShutdown() && playIntent === intent) {
          enriched.audioTracks.forEach { track ->
            if (isShutdown() || playIntent !== intent) return@launch
            if (track.url == alreadyLoadedAudio) return@forEach
            mpv.command("audio-add", track.url, "auto", track.title, track.language)
            addedExternalTracks = true
          }
          enriched.subtitles.forEach { track ->
            if (isShutdown() || playIntent !== intent) return@launch
            mpv.command("sub-add", track.url, "auto", track.title, track.language)
            addedExternalTracks = true
          }
        }
      }
      // Downloaded subtitle beside the video (or remembered from before) loads again on reopen;
      // skipped when the picker already handed subtitles over in the intent extras.
      if (!hasIntentSubs) {
        if (!isShutdown() && playIntent === intent) {
          val allowAutoSelect = savedState == null || savedState.sid < 0
          playerManager.wyzie.autoLoadForCurrentVideo(selectIfLoaded = allowAutoSelect)
          addedExternalTracks = true
        }
      }
      // Re-apply saved primary/secondary subtitle tracks and audio track once all
      // deferred/external tracks have finished registering in mpv.
      if (addedExternalTracks && savedState != null && !userModifiedTracks &&
        !isShutdown() && playIntent === intent
      ) {
        applySavedTracks(savedState, restoreAudio = !hasExplicitAudioPref)
      }
    }
  }

  private fun setIntentExtras(extras: android.os.Bundle?) {
    if (extras == null) return

    if (extras.containsKey("position")) {
      mpv.setPropertyInt("time-pos", extras.getInt("position", 0) / 1000)
    }

    if (extras.containsKey("subs")) {
      val subList = Utils.getParcelableArray<Uri>(extras, "subs")
      val subsToEnable = Utils.getParcelableArray<Uri>(extras, "subs.enable")

      for (suburi in subList) {
        val subfile = suburi.resolveUri(this) ?: continue
        val flag = if (subsToEnable.any { it == suburi }) "select" else "auto"
        Log.v(TAG, "Adding subtitles from intent extras: $subfile")
        mpv.command("sub-add", subfile, flag)
      }
    }
  }

  // -1 = unset (use mpv default), 0 = explicitly Off ("no"), >0 = track id.
  private fun trackIdOrDefault(property: String, default: Int = -1): Int {
    val raw = mpv.getPropertyString(property) ?: return default
    return if (raw == "no") 0 else raw.toIntOrNull() ?: default
  }

  private fun scheduleSaveState() {
    if (!fileLoaded || isRestoringState || isShutdown() || fileName.isBlank()) return
    userModifiedTracks = true
    saveDebounceJob?.cancel()
    saveDebounceJob = scope.launch {
      delay(300)
      if (!isRestoringState && !isShutdown() && fileLoaded) saveState()
    }
  }

  fun saveState() {
    val name = fileName
    // a file that never loaded must not overwrite the saved position
    if (name.isBlank() || !fileLoaded || !mpv.isInitialized) return
    val url = originalUrl
    val pos = mpv.prop["time-pos"] ?: 0
    val duration = mpv.prop["duration"] ?: 0
    val snapshot = PlaybackStateEntity(
      mediaTitle = name,
      // 0 means finished, -1 means not started; live/unknown duration keeps current pos
      lastPosition = when {
        pos <= 0 -> NOT_STARTED
        duration <= 0 -> pos
        pos < duration - 1 -> pos
        else -> 0
      },
      playbackSpeed = mpv.prop["speed"] ?: 1.0,
      sid = trackIdOrDefault("sid", -1),
      subDelay = delayMs("sub-delay"),
      subSpeed = mpv.prop["sub-speed"] ?: 1.0,
      secondarySid = trackIdOrDefault("secondary-sid", -1),
      secondarySubDelay = delayMs("secondary-sub-delay"),
      aid = trackIdOrDefault("aid", -1),
      audioDelay = delayMs("audio-delay"),
    )
    ioScope.launch {
      val keepOld = !playerPreferences.savePositionOnQuit.get()
      val state = if (keepOld) {
        snapshot.copy(
          lastPosition = playbackStateRepository.getVideoDataByTitle(name)?.lastPosition ?: NOT_STARTED,
        )
      } else {
        snapshot
      }
      Log.d(TAG, "Saving playback state")
      playbackStateRepository.upsert(state)
      if (url != null && pos > 0) {
        NetworkHistory.updateProgress(this@MediaPlaybackService, url, pos, duration)
      }
    }
  }

  private fun delayMs(property: String): Int = ((mpv.prop[property] ?: 0.0) * 1000.0).roundToInt()

  private fun applySavedTracks(state: PlaybackStateEntity, restoreAudio: Boolean) {
    isRestoringState = true
    try {
      // -1: no track choice was saved. 0: explicitly turned Off. Audio is never restored to "off".
      when {
        state.sid == 0 -> mpv.prop("sid", false)
        state.sid > 0 -> mpv.prop("sid", state.sid)
      }
      when {
        state.secondarySid == 0 -> mpv.prop("secondary-sid", false)
        state.secondarySid > 0 -> mpv.prop("secondary-sid", state.secondarySid)
      }
      if (restoreAudio && state.aid > 0) mpv.prop("aid", state.aid)
    } finally {
      isRestoringState = false
    }
  }

  private suspend fun loadVideoPlaybackState(
    mediaTitle: String,
    expectedIntent: Intent,
    restorePosition: Boolean,
    restoreAudio: Boolean,
  ): PlaybackStateEntity? {
    if (mediaTitle.isBlank()) return null
    val state = playbackStateRepository.getVideoDataByTitle(mediaTitle)
    if (isShutdown() || playIntent !== expectedIntent) return null
    val getDelay: (Int, Int?) -> Double = { preferenceDelay, stateDelay ->
      (stateDelay ?: preferenceDelay) / 1000.0
    }
    val subDelay = getDelay(subtitlesPreferences.defaultSubDelay.get(), state?.subDelay)
    val secondarySubDelay = getDelay(subtitlesPreferences.defaultSecondarySubDelay.get(), state?.secondarySubDelay)
    val audioDelay = getDelay(audioPreferences.defaultAudioDelay.get(), state?.audioDelay)
    isRestoringState = true
    try {
      state?.let {
        applySavedTracks(it, restoreAudio)
        mpv.prop("sub-delay", subDelay)
        mpv.prop("secondary-sub-delay", secondarySubDelay)
        if (it.playbackSpeed > 0.0) mpv.prop("speed", it.playbackSpeed)
        mpv.prop("audio-delay", audioDelay)
      }
      if (restorePosition && playerPreferences.savePositionOnQuit.get()) {
        state?.lastPosition?.let { if (it > 0) mpv.prop("time-pos", it) }
      }
      val subSpeed = state?.subSpeed?.takeIf { it > 0.0 } ?: subtitlesPreferences.defaultSubSpeed.get().toDouble()
      mpv.prop("sub-speed", subSpeed)
    } finally {
      isRestoringState = false
    }
    return state
  }

  private var isDucked = false

  private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener {
    when (it) {
      AudioManager.AUDIOFOCUS_LOSS -> {
        paused = true
        restoreAudioFocus = {}
      }

      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
        val oldRestore = restoreAudioFocus
        val wasPaused = paused
        paused = true
        restoreAudioFocus = {
          oldRestore()
          if (!wasPaused) paused = false
        }
      }

      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
        if (!isDucked) {
          isDucked = true
          val oldRestore = restoreAudioFocus
          mpv.command("multiply", "volume", "0.5")
          restoreAudioFocus = {
            oldRestore()
            if (isDucked) {
              mpv.command("multiply", "volume", "2")
              isDucked = false
            }
          }
        }
      }

      AudioManager.AUDIOFOCUS_GAIN -> {
        restoreAudioFocus()
        restoreAudioFocus = {}
      }
    }
  }

  private fun requestAudioFocus() {
    if (audioFocusRequest != null) return
    val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
      .setAudioAttributes(
        AudioAttributesCompat.Builder()
          .setUsage(AudioAttributesCompat.USAGE_MEDIA)
          .setContentType(AudioAttributesCompat.CONTENT_TYPE_MOVIE)
          .build(),
      )
      .setOnAudioFocusChangeListener(audioFocusChangeListener)
      .build()
    if (AudioManagerCompat.requestAudioFocus(audioManager, request) != AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
      audioFocusRequest = request
    } else {
      Log.d(TAG, "didn't get audio focus")
    }
  }

  private fun abandonAudioFocus() {
    audioFocusRequest?.let { AudioManagerCompat.abandonAudioFocusRequest(audioManager, it) }
    audioFocusRequest = null
    if (isDucked && mpv.isInitialized) {
      mpv.command("multiply", "volume", "2")
      isDucked = false
    }
    restoreAudioFocus = {}
  }

  private fun runGesture(gesture: SingleActionGesture, direction: Int, key: CustomKeyCodes) {
    when (gesture) {
      SingleActionGesture.None -> {}
      SingleActionGesture.Seek -> if (direction != 0) seekBy(direction)
      SingleActionGesture.PlayPause -> paused = !paused
      SingleActionGesture.Custom -> mpv.command("keypress", key.keyCode)
    }
  }

  // play and pause are separate session calls, so PlayPause sets instead of toggling
  private fun playOrPause(pause: Boolean) {
    val gesture = gesturePreferences.mediaPlayGesture.get()
    if (gesture == SingleActionGesture.PlayPause) paused = pause else runGesture(gesture, 0, CustomKeyCodes.MediaPlay)
  }

  private fun setupMediaSession() {
    mediaSession = MediaSessionCompat(this, "MediaPlaybackService").apply {
      setCallback(
        object : MediaSessionCompat.Callback() {
          override fun onPlay() = playOrPause(pause = false)
          override fun onPause() = playOrPause(pause = true)

          override fun onSkipToPrevious() =
            runGesture(gesturePreferences.mediaPreviousGesture.get(), -1, CustomKeyCodes.MediaPrevious)
          override fun onSkipToNext() =
            runGesture(gesturePreferences.mediaNextGesture.get(), 1, CustomKeyCodes.MediaNext)

          override fun onStop() = stopPlayback(fromOutside = true)
          override fun onSeekTo(pos: Long) {
            positionMs = pos
          }
        },
      )
      setSessionToken(sessionToken)
      setPlaybackState(
        PlaybackStateCompat.Builder()
          .setActions(availableActions)
          .setState(PlaybackStateCompat.STATE_PAUSED, 0, 1.0f)
          .build(),
      )
    }
  }

  private val availableActions: Long = PlaybackStateCompat.ACTION_PLAY or
    PlaybackStateCompat.ACTION_PAUSE or
    PlaybackStateCompat.ACTION_PLAY_PAUSE or
    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
    PlaybackStateCompat.ACTION_STOP or
    PlaybackStateCompat.ACTION_SEEK_TO

  private fun updateMediaSessionMetadata() {
    val metadataBuilder = MediaMetadataCompat.Builder()
      .putString(MediaMetadataCompat.METADATA_KEY_TITLE, mediaTitle)
      .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, mediaArtist)
      .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
      .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, mediaTitle)
      .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, mediaTitle.hashCode().toString())
    mediaThumbnail?.let {
      metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
      metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, it)
    }
    mediaSession.setMetadata(metadataBuilder.build())
  }

  private fun updatePlaybackState() {
    val currentSpeed = if (paused) 0f else (mpv.getPropertyDouble("speed")?.toFloat() ?: 1.0f)
    mediaSession.setPlaybackState(
      PlaybackStateCompat.Builder()
        .setActions(availableActions)
        .setState(
          if (paused) PlaybackStateCompat.STATE_PAUSED else PlaybackStateCompat.STATE_PLAYING,
          positionMs,
          currentSpeed,
        )
        .build(),
    )
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(
      NOTIFICATION_CHANNEL_ID,
      getString(R.string.notification_channel_name),
      NotificationManager.IMPORTANCE_LOW,
    ).apply {
      description = getString(R.string.notification_channel_description)
      setShowBadge(false)
      enableLights(false)
      enableVibration(false)
    }
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
    this,
    requestCode,
    Intent(this, MediaPlaybackService::class.java).setAction(action),
    PendingIntent.FLAG_IMMUTABLE,
  )

  private fun createNotification(): Notification {
    val openPlayer = PendingIntent.getActivity(
      this,
      0,
      Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
      .setContentTitle(mediaTitle)
      .setContentText(mediaArtist?.takeIf { it.isNotBlank() } ?: getString(R.string.notification_playing))
      .setSmallIcon(R.drawable.ic_launcher_foreground_monochrome)
      .setLargeIcon(mediaThumbnail)
      .setContentIntent(openPlayer)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setOnlyAlertOnce(true)
      .setOngoing(!paused)
      .addAction(
        R.drawable.baseline_fast_rewind_24,
        getString(R.string.notification_rewind),
        serviceIntent(ACTION_SKIP_BACKWARD, 4),
      )
      .addAction(
        if (paused) R.drawable.baseline_play_arrow_24 else R.drawable.baseline_pause_24,
        getString(if (paused) R.string.notification_play else R.string.notification_pause),
        if (paused) serviceIntent(ACTION_PLAY, 1) else serviceIntent(ACTION_PAUSE, 2),
      )
      .addAction(
        R.drawable.baseline_fast_forward_24,
        getString(R.string.notification_forward),
        serviceIntent(ACTION_SKIP_FORWARD, 3),
      )
      .addAction(
        R.drawable.sharp_shadow_24,
        getString(R.string.notification_stop),
        serviceIntent(ACTION_STOP, 5),
      )
      .setStyle(
        androidx.media.app.NotificationCompat.MediaStyle()
          .setMediaSession(mediaSession.sessionToken)
          .setShowActionsInCompactView(0, 1, 2),
      )
      .setColorized(true)
      .setColor(Color.BLUE)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .build()
  }

  private fun updateNotification() {
    if (!isForeground) return // only play when activity is not on the foreground
    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification())
  }
}
