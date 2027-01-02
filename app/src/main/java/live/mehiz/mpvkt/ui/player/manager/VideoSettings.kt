package live.mehiz.mpvkt.ui.player.manager

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.prop
import `is`.xyz.mpv.propFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.preferences.AdvancedPreferences
import live.mehiz.mpvkt.preferences.DecoderPreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.preferences.preference.deleteAndGet
import live.mehiz.mpvkt.ui.player.DebandSettings
import live.mehiz.mpvkt.ui.player.Debanding
import live.mehiz.mpvkt.ui.player.Decoder
import live.mehiz.mpvkt.ui.player.TAG
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.VideoFilters
import live.mehiz.mpvkt.ui.player.mapState
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class VideoSettings(
  private val mpv: MPV,
  private val decoderPreferences: DecoderPreferences,
  private val advancedPreferences: AdvancedPreferences,
  private val playerPreferences: PlayerPreferences,
  scope: CoroutineScope,
) {
  val decoder: StateFlow<Decoder> = mpv.propFlow<String>("hwdec-current")
    .mapState(scope, { Decoder.Auto }, Decoder::getDecoderFromValue)
  val isGpuNext: StateFlow<Boolean> = mpv.propFlow<String>("vo").mapState(scope, { false }) { it == "gpu-next" }
  val debanding: StateFlow<Debanding> = decoderPreferences.debanding.stateIn(scope)
  val debandSettings: Map<DebandSettings, StateFlow<Int>> =
    DebandSettings.entries.associateWith { mpv.propFlow(it.mpvProperty, 0) }
  val filters: Map<VideoFilters, StateFlow<Int>> = VideoFilters.entries.associateWith {
    mpv.propFlow(
      it.mpvProperty,
      0,
    )
  }
  val statisticsPage: StateFlow<Int> = advancedPreferences.enabledStatisticsPage.stateIn(scope)
  val aspect: StateFlow<VideoAspect> = playerPreferences.videoAspect.stateIn(scope)
  val ambientMode: StateFlow<Boolean> = playerPreferences.ambientMode.stateIn(scope)
  val videoAspectValue: StateFlow<Double> = mpv.propFlow("video-params/aspect", 0.0)
  val videoRotateValue: StateFlow<Int> = mpv.propFlow("video-params/rotate", 0)

  private val _mirror = MutableStateFlow(false)
  val mirror: StateFlow<Boolean> = _mirror.asStateFlow()

  private val _flipVertical = MutableStateFlow(false)
  val flipVertical: StateFlow<Boolean> = _flipVertical.asStateFlow()

  private var hwdecBeforeFlip: String? = null

  fun setDecoder(decoder: Decoder) {
    mpv.prop("hwdec", decoder.value)
  }

  fun cycleDecoder() {
    setDecoder(
      when (decoder.value) {
        Decoder.HWPlus -> Decoder.HW
        Decoder.HW -> Decoder.SW
        Decoder.SW -> Decoder.HWPlus
        Decoder.AutoCopy, Decoder.Auto -> Decoder.SW
      },
    )
  }

  /**
   * Toggle horizontal flip (mirror).
   * Zero-copy Android mediacodec ignores libmpv video filters, so temporarily switch
   * to mediacodec-copy while either flip is active and restore afterward.
   */
  fun toggleMirror() {
    setMirror(!_mirror.value)
  }

  fun setMirror(enabled: Boolean) {
    _mirror.value = enabled
    applyFlipFilters()
  }

  fun toggleFlipVertical() {
    setFlipVertical(!_flipVertical.value)
  }

  fun setFlipVertical(enabled: Boolean) {
    _flipVertical.value = enabled
    applyFlipFilters()
  }

  private fun applyFlipFilters() {
    val needFilter = _mirror.value || _flipVertical.value
    if (needFilter) {
      val currentHwdec = runCatching { mpv.getPropertyString("hwdec-current") }.getOrNull()
      if (currentHwdec == "mediacodec") {
        if (hwdecBeforeFlip == null) {
          hwdecBeforeFlip = runCatching { mpv.getPropertyString("hwdec") }.getOrNull() ?: "auto"
        }
        runCatching { mpv.prop("hwdec", "mediacodec-copy") }
      }
    } else if (hwdecBeforeFlip != null) {
      val prev = hwdecBeforeFlip!!
      hwdecBeforeFlip = null
      runCatching { mpv.prop("hwdec", prev) }
    }

    runCatching { mpv.command("vf", "remove", "@mirror") }
    runCatching { mpv.command("vf", "remove", "@vflip") }
    if (_mirror.value) {
      runCatching { mpv.command("vf", "add", "@mirror:hflip") }
    }
    if (_flipVertical.value) {
      runCatching { mpv.command("vf", "add", "@vflip:vflip") }
    }
  }

  fun toggleAmbientMode() {
    playerPreferences.ambientMode.set(!ambientMode.value)
  }

  fun stepFrameForward() {
    runCatching { mpv.command("frame-step") }
  }

  fun stepFrameBackward() {
    runCatching { mpv.command("frame-back-step") }
  }

  // On-demand getters only called while Frame Nav is open.
  // Keeping these out of permanent propFlow observers avoids firing per-frame JNI
  // callbacks on every frame during normal playback (which caused lag and frame skips).
  fun readEffectiveFps(): Double {
    val fps = runCatching { mpv.getPropertyDouble("container-fps") }.getOrNull() ?: 0.0
    return if (fps > 1.0 && fps < 240.0) fps else 30.0
  }

  fun readDurationSeconds(): Double =
    (runCatching { mpv.getPropertyDouble("duration") }.getOrNull() ?: 0.0).coerceAtLeast(0.0)

  fun readPositionSeconds(): Double =
    (runCatching { mpv.getPropertyDouble("time-pos") }.getOrNull() ?: 0.0).coerceAtLeast(0.0)

  fun readTotalFrameCount(): Int {
    val est = runCatching { mpv.getPropertyInt("estimated-frame-count") }.getOrNull() ?: 0
    if (est > 0) return est
    return (readDurationSeconds() * readEffectiveFps()).roundToInt().coerceAtLeast(1)
  }

  fun readCurrentFrameNumber(totalFrames: Int = readTotalFrameCount()): Int {
    val est = runCatching { mpv.getPropertyInt("estimated-frame-number") }.getOrNull() ?: -1
    val computed = if (est >= 0) {
      est + 1
    } else {
      (readPositionSeconds() * readEffectiveFps()).roundToInt() + 1
    }
    return computed.coerceIn(1, totalFrames.coerceAtLeast(1))
  }

  fun seekToFrame(frameOneBased: Int, totalFrames: Int = readTotalFrameCount()) {
    val targetFrame = frameOneBased.coerceIn(1, totalFrames.coerceAtLeast(1))
    val fps = readEffectiveFps()
    val dur = readDurationSeconds()
    val targetSeconds = ((targetFrame - 1).coerceAtLeast(0) / fps).coerceIn(0.0, dur)
    runCatching {
      mpv.prop("pause", true)
      mpv.command("seek", String.format(Locale.US, "%.4f", targetSeconds), "absolute+exact")
    }
  }

  fun grabLowResBitmap(width: Int = 64): Bitmap? {
    val raw = runCatching { mpv.grabThumbnail(width) }.getOrNull() ?: return null
    val flipH = _mirror.value
    val flipV = _flipVertical.value
    if (!flipH && !flipV) return raw
    return runCatching {
      val matrix = Matrix().apply {
        preScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
      }
      Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
        if (it !== raw) raw.recycle()
      }
    }.getOrDefault(raw)
  }

  /**
   * Captures the current video frame (without UI controls) and publishes it to Pictures/MPV UI
   * via MediaStore so it appears immediately in the Gallery on Android 7-16.
   */
  suspend fun takeScreenshot(
    context: Context,
    mediaTitle: String,
    includeSubtitles: Boolean = true,
  ): Result<String> = withContext(Dispatchers.IO) {
    val tempDir = File(context.cacheDir, "screenshots").apply { mkdirs() }
    val safeTitle = mediaTitle
      .substringBeforeLast('.')
      .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
      .trim('_')
      .take(40)
      .ifBlank { "frame" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    val fileName = "MPV_UI_${safeTitle}_$stamp.png"
    val tempFile = File(tempDir, fileName)
    try {
      val flags = if (includeSubtitles) "subtitles" else "video"
      val cmdOk = runCatching {
        mpv.command("screenshot-to-file", tempFile.absolutePath, flags)
        true
      }.getOrDefault(false)

      // Some streams/renderers may not flush screenshot-to-file synchronously; fallback to grabThumbnail.
      if (!cmdOk || !tempFile.exists() || tempFile.length() == 0L) {
        val fallback = runCatching { mpv.grabThumbnail(0) }.getOrNull()
          ?: return@withContext Result.failure(IllegalStateException("Could not capture current frame"))
        try {
          FileOutputStream(tempFile).use { out ->
            fallback.compress(Bitmap.CompressFormat.PNG, 100, out)
          }
        } finally {
          if (!fallback.isRecycled) fallback.recycle()
        }
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
          put(MediaStore.Images.Media.MIME_TYPE, "image/png")
          put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MPV UI")
          put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
          ?: return@withContext Result.failure(IllegalStateException("MediaStore rejected screenshot"))
        try {
          resolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { it.copyTo(out) }
          } ?: return@withContext Result.failure(IllegalStateException("Could not write screenshot"))
          val doneValues = ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
          }
          resolver.update(uri, doneValues, null, null)
        } catch (e: Exception) {
          runCatching { resolver.delete(uri, null, null) }
          throw e
        }
      } else {
        @Suppress("DEPRECATION")
        val dir = File(
          Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
          "MPV UI",
        ).apply { mkdirs() }
        val target = File(dir, fileName)
        tempFile.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/png"), null)
      }

      Result.success("Pictures/MPV UI/$fileName")
    } catch (e: Exception) {
      Log.w(TAG, "Screenshot failed: ${e.message}", e)
      Result.failure(e)
    } finally {
      runCatching { tempFile.delete() }
    }
  }

  fun setDebanding(debanding: Debanding) {
    decoderPreferences.debanding.set(debanding)
    // only one may be on
    mpv.prop("deband", if (debanding == Debanding.GPU) "yes" else "no")
    if (debanding == Debanding.CPU) {
      mpv.command("vf", "add", "@deband:gradfun=radius=12")
    } else {
      mpv.command("vf", "remove", "@deband")
    }
  }

  fun resetDebanding() {
    decoderPreferences.debanding.delete()
    mpv.prop("deband", "no")
    mpv.command("vf", "remove", "@deband")
    DebandSettings.entries.forEach { mpv.prop(it.mpvProperty, it.preference(decoderPreferences).deleteAndGet()) }
  }

  fun setDebandSetting(setting: DebandSettings, value: Int) {
    setting.preference(decoderPreferences).set(value)
    mpv.prop(setting.mpvProperty, value)
  }

  fun setFilter(filter: VideoFilters, value: Int) {
    filter.preference(decoderPreferences).set(value)
    mpv.prop(filter.mpvProperty, value)
  }

  fun resetFilters() {
    VideoFilters.entries.forEach { mpv.prop(it.mpvProperty, it.preference(decoderPreferences).deleteAndGet()) }
  }

  fun setStatisticsPage(page: Int) {
    val prev = statisticsPage.value
    val prevNative = prev >= 2
    val nextNative = page >= 2
    if (nextNative xor prevNative) mpv.command("script-binding", "stats/display-stats-toggle")
    if (nextNative) mpv.command("script-binding", "stats/display-page-$page")
    advancedPreferences.enabledStatisticsPage.set(page)
  }

  private val _abLoopA = MutableStateFlow<Float?>(null)
  val abLoopA: StateFlow<Float?> = _abLoopA.asStateFlow()

  private val _abLoopB = MutableStateFlow<Float?>(null)
  val abLoopB: StateFlow<Float?> = _abLoopB.asStateFlow()

  fun toggleAbLoop() {
    val pos = runCatching { mpv.getPropertyDouble("time-pos")?.toFloat() }.getOrNull() ?: return
    val a = _abLoopA.value
    val b = _abLoopB.value
    when {
      a == null -> {
        _abLoopA.value = pos
        _abLoopB.value = null
        runCatching { mpv.setPropertyDouble("ab-loop-a", pos.toDouble()) }
        runCatching { mpv.setPropertyString("ab-loop-b", "no") }
      }
      b == null -> {
        val start = minOf(a, pos)
        val end = maxOf(a, pos)
        if (end - start < 0.5f) return
        _abLoopA.value = start
        _abLoopB.value = end
        runCatching { mpv.setPropertyDouble("ab-loop-a", start.toDouble()) }
        runCatching { mpv.setPropertyDouble("ab-loop-b", end.toDouble()) }
      }
      else -> clearAbLoop()
    }
  }

  fun clearAbLoop() {
    _abLoopA.value = null
    _abLoopB.value = null
    if (mpv.isInitialized) {
      runCatching { mpv.setPropertyString("ab-loop-a", "no") }
      runCatching { mpv.setPropertyString("ab-loop-b", "no") }
    }
  }

  fun setAspect(aspect: VideoAspect, displayRatio: Double) {
    val (ratio, pan) = when (aspect) {
      VideoAspect.Crop -> -1.0 to 1.0
      VideoAspect.Fit -> -1.0 to 0.0
      VideoAspect.Stretch -> displayRatio to 0.0
    }
    mpv.prop("panscan", pan)
    mpv.prop("video-aspect-override", ratio)
    playerPreferences.videoAspect.set(aspect)
  }
}
