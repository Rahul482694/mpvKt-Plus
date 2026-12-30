package live.mehiz.mpvkt.ui.player.manager

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.Surface
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.prop
import `is`.xyz.mpv.propFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import live.mehiz.mpvkt.preferences.DecoderPreferences
import live.mehiz.mpvkt.ui.player.openContentFd
import kotlin.time.Duration.Companion.seconds

class Thumbnailer(
  private val mainMpv: MPV,
  private val context: Context,
  private val decoderPreferences: DecoderPreferences,
  parentScope: CoroutineScope,
) {
  // mpv work runs on this single thread
  private val dispatcher = Dispatchers.IO.limitedParallelism(1)
  private val job = Job(parentScope.coroutineContext[Job])
  private val scope = CoroutineScope(parentScope.coroutineContext + job + dispatcher)
  private val stateLock = Any()

  @Volatile
  private var closed = false
  @Volatile
  private var mpv: MPV? = null
  private var surface: Surface? = null
  private var surfaceSize = "0x0"

  /** Uri the main player was opened with: fd:// can't be shared, so content:// gets reopened. */
  @Volatile
  var sourceUri: Uri? = null

  private val requested = MutableStateFlow<Int?>(null)
  private val _aspect = MutableStateFlow<Float?>(null)

  val aspect = _aspect.asStateFlow()

  init {
    // started in the background right away so the first drag doesn't pay for mpv's startup
    scope.launch {
      if (closed) return@launch
      val instance = runCatching { createInstance() }.getOrNull() ?: return@launch
      if (closed) {
        instance.close()
        return@launch
      }
      mpv = instance
      applySurfaceState(instance)
    }
    mainMpv.eventFlow
      .filter { it.first == MPV.mpvEvent.MPV_EVENT_FILE_LOADED }
      .onEach { load() }
      .launchIn(scope)
    // follows decoder switches made from the player UI too (maybe the player shows no frames with hwdec or sw?)
    mainMpv.propFlow<String>("hwdec")
      .filterNotNull()
      .onEach { hwdec -> if (!closed) mpv?.prop("hwdec", hwdec) }
      .launchIn(scope)
    // while a seek is decoding only the latest request survives
    requested
      .filterNotNull()
      .onEach(::seek)
      .launchIn(scope)
  }

  // Which second to show? set to null when not previewing
  fun request(seconds: Int?) {
    requested.value = seconds
  }

  fun attachSurface(surface: Surface, width: Int, height: Int) {
    synchronized(stateLock) {
      this.surface = surface
      surfaceSize = "${width}x$height"
    }
    scope.launch {
      if (!closed) mpv?.let(::applySurfaceState)
    }
  }

  fun resizeSurface(width: Int, height: Int) {
    val size = synchronized(stateLock) {
      surfaceSize = "${width}x$height"
      surfaceSize
    }
    scope.launch {
      if (!closed) mpv?.prop("android-surface-size", size)
    }
  }

  fun detachSurface() {
    synchronized(stateLock) {
      surface = null
    }
    scope.launch {
      if (!closed) mpv?.let(::applySurfaceState)
    }
  }

  fun close(onClosed: (() -> Unit)? = null) {
    if (closed) {
      onClosed?.invoke()
      return
    }
    closed = true
    job.cancel()
    CoroutineScope(dispatcher).launch {
      mpv?.close()
      mpv = null
      onClosed?.invoke()
    }
  }

  private fun applySurfaceState(instance: MPV) {
    val (currentSurface, currentSize) = synchronized(stateLock) { surface to surfaceSize }
    if (currentSurface == null) {
      instance.prop("vo", "null")
      instance.prop("force-window", "no")
      instance.detachSurface()
    } else {
      instance.attachSurface(currentSurface)
      instance.prop("android-surface-size", currentSize)
      instance.prop("force-window", "yes")
      instance.prop("vo", if (decoderPreferences.gpuNext.get()) "gpu-next" else "gpu")
    }
  }

  private fun load() {
    if (closed) return
    val instance = mpv ?: return
    requested.value = null
    _aspect.value = null
    val path = mainMpv.getPropertyString("path")
    // local video only, like thumbfast's defaults: no network streams, audio files or cover art
    val file = when {
      path == null || (path.contains("://") && !path.startsWith("fd") && !path.startsWith("file://")) -> null
      mainMpv.getPropertyBoolean("demuxer-via-network") == true -> null
      mainMpv.getPropertyString("current-tracks/video/id") == null -> null
      mainMpv.getPropertyBoolean("current-tracks/video/image") == true -> null

      // our own fd, closed by mpv on unload
      path.startsWith("fd") ->
        sourceUri?.takeIf { it.scheme == "content" }?.openContentFd(context)

      else -> path
    }
    if (closed) {
      if (file?.startsWith("fdclose://") == true) {
        file.removePrefix("fdclose://").toIntOrNull()?.let { fd ->
          runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
        }
      }
      return
    }
    if (file == null) instance.command("stop") else instance.command("loadfile", file)
  }

  private fun createInstance(): MPV {
    // empty config dir so the user's mpv.conf and scripts don't run in here
    val dir = context.cacheDir.resolve("thumbnailer").apply { mkdirs() }.path
    return MPV(context, configDir = dir, cacheDir = dir).apply {
      setOptionString("profile", "fast")
      prop("msg-level", "all=error")
      // idle=yes so it never shutdown automatically
      prop("idle", "yes")
      prop("keep-open", "always")
      prop("vo", "null")
      prop("aid", "no")
      prop("sid", "no")
      prop("hwdec", if (!closed) mainMpv.getPropertyString("hwdec") ?: "no" else "no")
      if (decoderPreferences.useYUV420P.get()) prop("vf", "format=yuv420p")
      prop("vd-lavc-film-grain", "cpu")
      // speed over quality, the preview is tiny
      prop("hr-seek", "no")
      prop("vd-lavc-skiploopfilter", "all")
      prop("vd-lavc-fast", "yes")
      prop("vd-lavc-o", "lowres=2")
      prop("scale", "bilinear")
      prop("dscale", "bilinear")
      prop("cscale", "bilinear")
      prop("pause", true)
      propFlow<Boolean>("pause")
        .onEach { if (it == false && !closed) prop("pause", true) }
        .launchIn(scope)
    }
  }

  // throttle requests
  private suspend fun seek(seconds: Int) {
    val instance = mpv ?: return
    if (closed) return
    val restarted = withTimeoutOrNull(2.seconds) {
      instance.eventFlow
        .onSubscription { instance.command("seek", seconds.toString(), "absolute+keyframes") }
        .first { it.first == MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART }
    }
    if (restarted != null && !closed && mpv === instance) {
      _aspect.value = instance.getPropertyFloat("video-params/aspect")
    }
  }
}
