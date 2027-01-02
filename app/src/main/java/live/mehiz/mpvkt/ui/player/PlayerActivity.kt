package live.mehiz.mpvkt.ui.player

import android.annotation.SuppressLint
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.torrent.PreparedTorrent
import live.mehiz.mpvkt.torrent.TorrentStreamEngine
import live.mehiz.mpvkt.torrent.TorrentVideoFile
import live.mehiz.mpvkt.ui.home.HomeScreen
import live.mehiz.mpvkt.ui.home.NetworkHistory
import live.mehiz.mpvkt.ui.home.YtDlpResolver
import live.mehiz.mpvkt.ui.home.firstLink
import live.mehiz.mpvkt.ui.home.needsYtDlp
import live.mehiz.mpvkt.ui.home.playerIntent
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.propFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.ui.player.controls.PlayerControls
import live.mehiz.mpvkt.ui.player.controls.components.AmbientBackdrop
import live.mehiz.mpvkt.ui.player.controls.components.FrameNavOverlay
import live.mehiz.mpvkt.ui.theme.MpvKtTheme

@Suppress("TooManyFunctions")
class PlayerActivity : AppCompatActivity() {

  private var service: MediaPlaybackService? = null
  private lateinit var player: MPVView
  private val mpv get() = player.mpv
  private val viewModel: PlayerViewModel by viewModels {
    PlayerViewModelFactory(service!!.playerManager, initialBrightness())
  }
  private val playerManager get() = service!!.playerManager

  val windowInsetsController by lazy { WindowCompat.getInsetsController(window, window.decorView) }
  private val playerPreferences = App.graph.playerPreferences

  private var loadIntentOnConnect = false
  private var pipRect: android.graphics.Rect? = null
  val isPipSupported by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
  private var pipReceiver: BroadcastReceiver? = null

  private val serviceConnection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
      val service = (binder as MediaPlaybackService.MediaPlaybackBinder).service
      this@PlayerActivity.service = service
      player = MPVView(this@PlayerActivity, service)
      onPlayerReady(service)
      // also reload if Android had killed the service while we were away
      if (loadIntentOnConnect || !service.hasMedia) open(intent)
      loadIntentOnConnect = false
    }

    // only on a service crash; the activity has nothing to show without it
    override fun onServiceDisconnected(name: ComponentName?) {
      service = null
      finish()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    loadIntentOnConnect = savedInstanceState == null
    val serviceIntent = Intent(this, MediaPlaybackService::class.java)
    startService(serviceIntent)
    bindService(serviceIntent, serviceConnection, BIND_AUTO_CREATE)
  }

  private fun onPlayerReady(service: MediaPlaybackService) {
    setOrientation()
    setContent {
      MpvKtTheme {
        val frameNavShown by viewModel.frameNavShown.collectAsState()
        BackHandler(enabled = frameNavShown) {
          viewModel.closeFrameNav()
        }
        Box(modifier = Modifier.fillMaxSize()) {
          AndroidView(
            factory = { player },
            modifier = Modifier.onGloballyPositioned {
              pipRect = it.boundsInWindow().toAndroidRect()
            },
          )
          AmbientBackdrop(
            playerManager = service.playerManager,
            surfaceView = player,
          )
          val liveStats by playerPreferences.liveStatsOverlay.changes()
            .collectAsState(initial = playerPreferences.liveStatsOverlay.get())
          val statsPage by service.playerManager.video.statisticsPage.collectAsState()
          if (liveStats || statsPage == 1) {
            live.mehiz.mpvkt.ui.player.controls.components.LiveStatsOverlay(
              mpv = mpv,
              visible = true,
              modifier = Modifier.align(Alignment.TopStart),
            )
          }
          if (frameNavShown) {
            FrameNavOverlay(
              playerManager = service.playerManager,
              onDismiss = viewModel::closeFrameNav,
            )
          } else {
            PlayerControls(
              viewModel = viewModel,
              onBackPress = ::finish,
            )
          }
          val loadFailed by service.loadFailedState.collectAsState()
          if (loadFailed) {
            AlertDialog(
              onDismissRequest = { finish() },
              title = { Text("Could not play this video") },
              text = {
                Text(
                  "This format or codec may not be supported by your hardware decoder. " +
                    "Try switching to the software (SW) decoder, or check Settings → Extra format support " +
                    "for optional subtitle fonts, shaders, and helper scripts.",
                )
              },
              confirmButton = {
                TextButton(
                  onClick = {
                    service.playerManager.video.setDecoder(Decoder.SW)
                    service.play(intent)
                  },
                ) { Text("Try SW decoder") }
              },
              dismissButton = {
                TextButton(onClick = { finish() }) { Text("Close") }
              },
            )
          }
          resolveStatus?.let { status ->
            Column(
              modifier = Modifier.align(Alignment.Center),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              CircularProgressIndicator()
              Text(status, color = Color.White)
            }
          }
          pendingTorrent?.let { prepared ->
            AlertDialog(
              onDismissRequest = {
                pendingTorrent = null
                TorrentStreamEngine.stopStream(deleteFiles = true)
                if (service.hasMedia != true) finish()
              },
              title = {
                Text(
                  text = prepared.name,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              },
              text = {
                LazyColumn(
                  modifier = Modifier.heightIn(max = 320.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  items(prepared.videoFiles, key = { it.index }) { file ->
                    Column(
                      modifier = Modifier
                        .fillMaxWidth()
                        .clickable { startTorrentFile(prepared, file) }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                      Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = formatTorrentBytes(file.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
              },
              confirmButton = {},
              dismissButton = {
                TextButton(
                  onClick = {
                    pendingTorrent = null
                    TorrentStreamEngine.stopStream(deleteFiles = true)
                    if (service.hasMedia != true) finish()
                  },
                ) {
                  Text(getString(R.string.generic_cancel))
                }
              },
            )
          }
        }
      }
    }

    viewModel.eventFlow
      .onEach { event ->
        when (event) {
          is PlayerViewModel.Event.SetupCustomButtons -> service.setupCustomButtons(event.buttons)

          is PlayerViewModel.Event.ChangeBrightness -> changeBrightnessTo(event.brightness)

          is PlayerViewModel.Event.ApplyVideoAspect -> service.playerManager.video.setAspect(
            event.aspect,
            displayRatio(),
          )

          is PlayerViewModel.Event.SetControls -> setControls(event.visible)

          is PlayerViewModel.Event.SoftwareKeyboard -> setSoftwareKeyboard(event.action)

          PlayerViewModel.Event.CycleRotation -> cycleScreenRotations()
        }
      }
      .launchIn(lifecycleScope)

    service.closeRequests
      .onEach { finishAndRemoveTask() }
      .launchIn(lifecycleScope)

    observePlayer()
    restoreBrightness()
    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
      service.exitBackground()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPipSupported) {
        setPictureInPictureParams(createPipParams())
      }
    }
  }

  // replaces the mpv observer: state comes in as flows, collected only while the UI is visible
  @SuppressLint("NewApi")
  private fun observePlayer() {
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        mpv.propFlow<Boolean>("pause")
          .filterNotNull()
          .onEach {
            if (it) {
              window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
              window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (isPipSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && service != null) {
              runCatching { setPictureInPictureParams(createPipParams()) }
            }
          }
          .launchIn(this)

        mpv.propFlow<Boolean>("eof-reached")
          .filter {
            it == true &&
              playerPreferences.closeAfterReachingEndOfVideo.get() &&
              !playerPreferences.autoNextEpisode.get() &&
              live.mehiz.mpvkt.queue.PlaybackQueue.nextInQueue(intent?.dataString) == null
          }
          .onEach { finish() }
          .launchIn(this)

        mpv.propFlow<Double>("video-params/aspect")
          .filterNotNull()
          .filter { isPipSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O }
          .onEach { runCatching { setPictureInPictureParams(createPipParams()) } }
          .launchIn(this)

        mpv.eventFlow
          .filter { (eventId, _) -> eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED }
          .onEach {
            setOrientation()
            viewModel.changeVideoAspect(playerManager.video.aspect.value)
          }
          .launchIn(this)
      }
    }
  }

  private val showStatusBar = playerPreferences.showSystemStatusBar.get()
  private fun setControls(visible: Boolean) {
    val insetsController = WindowCompat.getInsetsController(window, window.decorView)
    if (visible) {
      if (showStatusBar) insetsController.show(WindowInsetsCompat.Type.statusBars())
    } else {
      insetsController.hide(WindowInsetsCompat.Type.statusBars())
    }
  }

  private fun initialBrightness(): Float = runCatching {
    Settings.System.getFloat(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
      .normalize(0f, 255f, 0f, 1f)
      .coerceIn(0f, 1f)
  }.getOrElse { 0f }

  @Suppress("DEPRECATION")
  private fun displayRatio(): Double {
    val metrics = DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
    return metrics.widthPixels / metrics.heightPixels.toDouble()
  }

  @Suppress("DEPRECATION")
  private fun setSoftwareKeyboard(action: PlayerViewModel.KeyboardAction) {
    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
    when (action) {
      PlayerViewModel.KeyboardAction.Show ->
        imm.showSoftInput(window.decorView, InputMethodManager.SHOW_IMPLICIT)
      PlayerViewModel.KeyboardAction.Hide ->
        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
      PlayerViewModel.KeyboardAction.Toggle ->
        imm.toggleSoftInput(InputMethodManager.SHOW_IMPLICIT, 0)
    }
  }

  private fun changeBrightnessTo(brightness: Float) {
    window.attributes = window.attributes.apply {
      screenBrightness = brightness
    }
  }

  private fun restoreBrightness() {
    if (!playerPreferences.rememberBrightness.get()) return
    playerPreferences.defaultBrightness.get().let {
      if (it != -1f) viewModel.changeBrightnessTo(it)
    }
  }

  private fun cycleScreenRotations() {
    requestedOrientation = when (requestedOrientation) {
      ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
      ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
      ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
      -> {
        playerPreferences.orientation.set(PlayerOrientation.SensorPortrait)
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
      }

      else -> {
        playerPreferences.orientation.set(PlayerOrientation.SensorLandscape)
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      }
    }
  }

  override fun onDestroy() {
    Log.d(TAG, "Exiting")
    resolver.cancel()
    resolveJob?.cancel()
    pipReceiver?.let {
      runCatching { unregisterReceiver(it) }
      pipReceiver = null
    }
    if (isFinishing) service?.stopPlayback()
    runCatching { unbindService(serviceConnection) }
    service = null
    super.onDestroy()
  }

  override fun finish() {
    setReturnIntent()
    super.finish()
  }

  override fun onStart() {
    super.onStart()
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    @Suppress("DEPRECATION")
    window.decorView.systemUiVisibility =
      View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
      View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
      View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
      View.SYSTEM_UI_FLAG_LOW_PROFILE
    windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
    windowInsetsController.hide(WindowInsetsCompat.Type.navigationBars())
    windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode = if (playerPreferences.drawOverDisplayCutout.get()) {
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        } else {
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
      }
    }

    service?.exitBackground() ?: return
    restoreBrightness()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPipSupported) {
      runCatching { setPictureInPictureParams(createPipParams()) }
    }
  }

  override fun onStop() {
    window.attributes.screenBrightness.let {
      if (playerPreferences.rememberBrightness.get() && it != -1f) {
        playerPreferences.defaultBrightness.set(it)
      }
    }
    service?.let { service ->
      service.saveState()
      if (!isFinishing) {
        // Background caching: a paused network video keeps fetching
        // ahead in the foreground service (with notification) even
        // when automatic background playback is off. Closing/stopping
        // playback still stops it; local files are not cached.
        if (playerPreferences.automaticBackgroundPlayback.get() ||
          (service.isNetworkStream && service.backgroundCacheOn)
        ) {
          service.enterBackground()
        } else {
          viewModel.pause()
        }
      }
    }
    super.onStop()
  }

  private val shouldEnterPip: Boolean
    get() = service != null &&
      isPipSupported &&
      !playerManager.playback.paused.value &&
      playerPreferences.automaticallyEnterPip.get()

  private fun enterPipSafely() {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        enterPictureInPictureMode(createPipParams())
      } else {
        @Suppress("DEPRECATION")
        enterPictureInPictureMode()
      }
    } catch (e: Exception) {
      Log.w(TAG, "Unable to enter PiP: ${e.message}")
    }
  }

  @SuppressLint("NewApi")
  override fun onUserLeaveHint() {
    if (shouldEnterPip) enterPipSafely()
    super.onUserLeaveHint()
  }

  @SuppressLint("NewApi")
  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    if (shouldEnterPip && viewModel.sheetShown.value == Sheets.None && viewModel.panelShown.value == Panels.None) {
      enterPipSafely()
    } else {
      @Suppress("DEPRECATION")
      super.onBackPressed()
    }
  }

  override fun onResume() {
    super.onResume()
    if (service == null) return
    playerManager.audio.refreshStreamVolume()
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    if (service != null) {
      if (!isInPictureInPictureMode) {
        viewModel.changeVideoAspect(playerManager.video.aspect.value)
      } else {
        viewModel.hideControls()
      }
    }
    super.onConfigurationChanged(newConfig)
  }

  private fun setReturnIntent() {
    if (service == null) return
    Log.d(TAG, "setting return intent")
    setResult(
      RESULT_OK,
      Intent(RESULT_INTENT).apply {
        putExtra("position", playerManager.playback.position.value * 1000)
        putExtra("duration", playerManager.playback.duration.value * 1000)
      },
    )
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (service == null) loadIntentOnConnect = true else open(intent)
  }

  private var resolveJob: Job? = null
  private var resolveStatus by mutableStateOf<String?>(null)
  private var pendingTorrent by mutableStateOf<PreparedTorrent?>(null)
  private val resolver = YtDlpResolver()

  private fun isTorrentIntent(intent: Intent): Boolean {
    if (intent.getBooleanExtra(HomeScreen.EXTRA_IS_TORRENT, false)) return false
    val dataStr = intent.dataString.orEmpty()
    if (TorrentStreamEngine.isMagnetLink(dataStr)) return true
    if (intent.action == Intent.ACTION_SEND &&
      TorrentStreamEngine.isMagnetLink(TorrentStreamEngine.firstMagnetLink(intent.getStringExtra(Intent.EXTRA_TEXT)))
    ) return true
    val type = intent.type.orEmpty().lowercase()
    if (type == "application/x-bittorrent") return true
    return dataStr.substringBefore('?').lowercase().endsWith(".torrent")
  }

  private fun startTorrentFile(prepared: PreparedTorrent, file: TorrentVideoFile) {
    pendingTorrent = null
    resolveStatus = "Starting torrent stream…"
    resolveJob = lifecycleScope.launch {
      try {
        val session = TorrentStreamEngine.startStream(this@PlayerActivity, prepared, file.index)
        resolveStatus = null
        val playable = Intent(Intent.ACTION_VIEW, Uri.parse(session.streamUrl)).apply {
          putExtra(HomeScreen.EXTRA_IS_TORRENT, true)
          putExtra("title", session.title)
        }
        setIntent(playable)
        startPlayback(playable)
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        resolveStatus = null
        Toast.makeText(this@PlayerActivity, t.message ?: "Failed to start torrent.", Toast.LENGTH_LONG).show()
        if (service?.hasMedia != true) finish()
      }
    }
  }

  private fun formatTorrentBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
  }

  /** The page link in a share or "open with" intent that yt-dlp has to resolve first. */
  private fun pageLink(intent: Intent): String? {
    if (intent.hasExtra(HomeScreen.EXTRA_ORIGINAL_URL) || intent.hasExtra(Intent.EXTRA_STREAM)) return null
    val type = intent.type.orEmpty()
    if (type.startsWith("video/") || type.startsWith("audio/")) return null
    val link = when (intent.action) {
      Intent.ACTION_SEND -> firstLink(intent.getStringExtra(Intent.EXTRA_TEXT))
      Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
      else -> null
    }
    return link?.takeIf(::needsYtDlp)
  }

  private fun open(intent: Intent) {
    resolveJob?.cancel()
    resolveStatus = null
    pendingTorrent = null
    if (isTorrentIntent(intent)) {
      resolveStatus = "Connecting to peers…"
      resolveJob = lifecycleScope.launch {
        try {
          val magnet = TorrentStreamEngine.firstMagnetLink(intent.dataString)
            ?: TorrentStreamEngine.firstMagnetLink(intent.getStringExtra(Intent.EXTRA_TEXT))
          val prepared = if (magnet != null) {
            TorrentStreamEngine.prepareMagnet(this@PlayerActivity, magnet) { resolveStatus = it }
          } else {
            val uri = intent.data ?: throw IllegalStateException("Missing torrent file.")
            val bytes = withContext(Dispatchers.IO) {
              contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not read torrent file.")
            }
            TorrentStreamEngine.prepareTorrentBytes(bytes)
          }
          resolveStatus = null
          if (prepared.videoFiles.size == 1) {
            startTorrentFile(prepared, prepared.videoFiles.first())
          } else {
            pendingTorrent = prepared
          }
        } catch (ce: CancellationException) {
          TorrentStreamEngine.stopStream(deleteFiles = true)
          throw ce
        } catch (t: Throwable) {
          resolveStatus = null
          Toast.makeText(this@PlayerActivity, t.message ?: "Failed to open torrent.", Toast.LENGTH_LONG).show()
          if (service?.hasMedia != true) finish()
        }
      }
      return
    }
    val link = pageLink(intent)
    if (link == null) {
      // shared text that is a direct media link, possibly with words around it
      val direct = intent.takeIf { it.action == Intent.ACTION_SEND && !it.hasExtra(Intent.EXTRA_STREAM) }
        ?.let { firstLink(it.getStringExtra(Intent.EXTRA_TEXT)) }
      startPlayback(if (direct == null) intent else Intent(Intent.ACTION_VIEW, Uri.parse(direct)))
      return
    }
    resolveStatus = getString(R.string.home_resolving_ytdlp)
    resolveJob = lifecycleScope.launch {
      val resumeSeconds = NetworkHistory.get(this@PlayerActivity, link)?.positionSeconds ?: 0
      val resolved = try {
        resolver.resolve(this@PlayerActivity, link) { resolveStatus = it }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Toast.makeText(this@PlayerActivity, e.message, Toast.LENGTH_LONG).show()
        resolveStatus = null
        if (service?.hasMedia != true) finish()
        return@launch
      }
      NetworkHistory.recordOpened(this@PlayerActivity, link, resolved.title, ytdlp = true)
      resolveStatus = null
      val playable = playerIntent(this@PlayerActivity, link, resolved, resumeSeconds)
      setIntent(playable)
      startPlayback(playable)
    }
  }

  private fun startPlayback(intent: Intent) {
    val service = service ?: return
    service.play(intent)
    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
      !playerPreferences.automaticBackgroundPlayback.get()
    ) {
      viewModel.pause()
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  fun createPipParams(pausedOverride: Boolean? = null): PictureInPictureParams {
    val isPaused = pausedOverride ?: playerManager.playback.paused.value
    val builder = PictureInPictureParams.Builder()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      builder.setTitle(mpv.getPropertyString("media-title") ?: service?.fileName)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val autoEnter = playerPreferences.automaticallyEnterPip.get()
      val playing = !isPaused
      builder.setAutoEnterEnabled(playing && autoEnter)
      builder.setSeamlessResizeEnabled(playing && autoEnter)
    }
    builder.setActions(createPipActions(this, isPaused))
    builder.setSourceRectHint(pipRect)
    mpv.getPropertyInt("video-params/h")?.let { height ->
      val width = (height * (player.getVideoOutAspect() ?: return@let)).toInt()
      if (width > 0 && height > 0) {
        val ratio = width.toFloat() / height.toFloat()
        if (ratio in 0.42f..2.38f) builder.setAspectRatio(Rational(width, height))
      }
    }
    return builder.build()
  }

  override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
    if (!isInPictureInPictureMode) {
      pipReceiver?.let {
        runCatching { unregisterReceiver(it) }
        pipReceiver = null
      }
      super.onPictureInPictureModeChanged(false, newConfig)
      return
    }
    if (service == null) {
      super.onPictureInPictureModeChanged(true, newConfig)
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      runCatching { setPictureInPictureParams(createPipParams()) }
    }
    viewModel.hideControls()
    viewModel.hideSeekBar()
    viewModel.isBrightnessSliderShown.update { false }
    viewModel.isVolumeSliderShown.update { false }
    viewModel.sheetShown.update { Sheets.None }
    pipReceiver?.let { runCatching { unregisterReceiver(it) } }
    pipReceiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || intent.action != PIP_INTENTS_FILTER || service == null || isDestroyed) return
        val pausedOverride = when (intent.getIntExtra(PIP_INTENT_ACTION, 0)) {
          PIP_PAUSE -> {
            viewModel.pause()
            true
          }
          PIP_PLAY -> {
            viewModel.unpause()
            false
          }
          PIP_FF -> {
            viewModel.rightSeek()
            null
          }
          PIP_FR -> {
            viewModel.leftSeek()
            null
          }
          else -> null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          runCatching { setPictureInPictureParams(createPipParams(pausedOverride)) }
        }
      }
    }
    ContextCompat.registerReceiver(
      this,
      pipReceiver,
      IntentFilter(PIP_INTENTS_FILTER),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    super.onPictureInPictureModeChanged(true, newConfig)
  }

  private fun setOrientation() {
    requestedOrientation = when (playerPreferences.orientation.get()) {
      PlayerOrientation.Free -> ActivityInfo.SCREEN_ORIENTATION_SENSOR

      PlayerOrientation.Video -> if ((player.getVideoOutAspect() ?: 0.0) > 1.0) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      } else {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
      }

      PlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

      PlayerOrientation.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT

      PlayerOrientation.SensorPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

      PlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

      PlayerOrientation.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE

      PlayerOrientation.SensorLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    if (service == null) return super.onKeyDown(keyCode, event)
    return when (keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP -> {
        viewModel.changeVolumeBy(1)
        viewModel.displayVolumeSlider()
        true
      }

      KeyEvent.KEYCODE_VOLUME_DOWN -> {
        viewModel.changeVolumeBy(-1)
        viewModel.displayVolumeSlider()
        true
      }

      KeyEvent.KEYCODE_DPAD_RIGHT -> {
        viewModel.handleRightDoubleTap()
        true
      }

      KeyEvent.KEYCODE_DPAD_LEFT -> {
        viewModel.handleLeftDoubleTap()
        true
      }

      KeyEvent.KEYCODE_SPACE -> {
        if (event?.repeatCount == 0) viewModel.pauseUnpause()
        true
      }

      KeyEvent.KEYCODE_MEDIA_STOP -> {
        if (event?.repeatCount == 0) finish()
        true
      }

      KeyEvent.KEYCODE_MEDIA_REWIND -> {
        viewModel.handleLeftDoubleTap()
        true
      }

      KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
        viewModel.handleRightDoubleTap()
        true
      }

      // other keys should be bound by the user in input.conf ig
      else -> (event?.let { player.onKey(it) } == true) || super.onKeyDown(keyCode, event)
    }
  }

  override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
    (service != null && event != null && player.onKey(event)) || super.onKeyUp(keyCode, event)

  companion object {
    // action of result intent
    private const val RESULT_INTENT = "live.mehiz.mpvkt.ui.player.PlayerActivity.result"
  }
}

const val TAG = "mpvKt"
