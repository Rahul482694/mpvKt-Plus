package live.mehiz.mpvkt.ui.player.controls.components

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.manager.PlayerManager
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Zero-lag ambient glow rendered strictly inside letterbox/pillarbox bars outside the active
 * video rectangle.
 *
 * Performance & landscape fix:
 * - On Android 8+ (API 26+), samples directly from the rendered SurfaceView via PixelCopy
 *   instead of calling mpv.grabThumbnail() on the live decoder pipeline (which stalled libmpv
 *   and caused frame drops/lag).
 * - Crops the captured bitmap strictly to the active video sub-rect before blurring so
 *   pillarboxed/letterboxed landscape videos emit real colored light instead of blurring
 *   black bars into black bars.
 * - Uses a single non-restarting sampling loop (not keyed on playback position).
 */
@Composable
fun AmbientBackdrop(
  playerManager: PlayerManager,
  surfaceView: SurfaceView,
  modifier: Modifier = Modifier,
) {
  val ambientEnabled by playerManager.video.ambientMode.collectAsState()
  if (!ambientEnabled) return

  val aspectMode by playerManager.video.aspect.collectAsState()
  if (aspectMode == VideoAspect.Crop || aspectMode == VideoAspect.Stretch) return

  val rawAspect by playerManager.video.videoAspectValue.collectAsState()
  val rotation by playerManager.video.videoRotateValue.collectAsState()
  val paused by playerManager.playback.paused.collectAsState()

  val videoAspect = remember(rawAspect, rotation) {
    if (rawAspect < 0.01) {
      0.0
    } else {
      val normRot = ((rotation % 180) + 180) % 180
      if (normRot == 90) 1.0 / rawAspect else rawAspect
    }
  }
  if (videoAspect <= 0.01) return

  var blurredBitmap by remember { mutableStateOf<Bitmap?>(null) }
  val copyThread = remember {
    HandlerThread("mpv-ui-ambient").apply { start() }
  }
  val copyHandler = remember(copyThread) { Handler(copyThread.looper) }

  DisposableEffect(copyThread) {
    onDispose {
      runCatching { copyThread.quitSafely() }
    }
  }

  LaunchedEffect(ambientEnabled, paused, videoAspect) {
    while (isActive) {
      val captured = captureSurfaceSample(
        surfaceView = surfaceView,
        copyHandler = copyHandler,
        playerManager = playerManager,
        videoAspect = videoAspect,
      )
      if (captured != null) {
        val next = withContext(Dispatchers.Default) {
          try {
            fastBoxBlur(captured, radius = 6, passes = 2)
          } finally {
            if (!captured.isRecycled) captured.recycle()
          }
        }
        blurredBitmap = next
      }
      if (paused) break
      delay(1400L)
    }
  }

  val bmp = blurredBitmap ?: return
  Crossfade(
    targetState = bmp,
    animationSpec = tween(durationMillis = 700),
    label = "ambient_backdrop_crossfade",
    modifier = modifier.fillMaxSize(),
  ) { current ->
    val imageBitmap = remember(current) { current.asImageBitmap() }
    Canvas(modifier = Modifier.fillMaxSize()) {
      val cw = size.width
      val ch = size.height
      if (cw <= 1f || ch <= 1f) return@Canvas
      val containerAspect = (cw / ch).toDouble()

      if (containerAspect > videoAspect + 0.02) {
        // Left & right pillarbox bars (e.g. 4:3, 1:1, or 9:16 video in landscape)
        val videoW = (ch * videoAspect).toFloat().coerceAtMost(cw)
        val barW = ((cw - videoW) / 2f).coerceAtLeast(0f)
        if (barW < 2f) return@Canvas
        val barWInt = barW.roundToInt()
        val chInt = ch.roundToInt()
        val rightX = (cw - barW).roundToInt()

        // Mirror left/right edges outward from the active video for natural ambient spread
        val halfSrcW = (imageBitmap.width / 2).coerceAtLeast(1)
        drawImage(
          image = imageBitmap,
          srcOffset = IntOffset.Zero,
          srcSize = IntSize(halfSrcW, imageBitmap.height),
          dstOffset = IntOffset(0, 0),
          dstSize = IntSize(barWInt, chInt),
          alpha = 0.85f,
        )
        drawImage(
          image = imageBitmap,
          srcOffset = IntOffset((imageBitmap.width - halfSrcW).coerceAtLeast(0), 0),
          srcSize = IntSize(halfSrcW, imageBitmap.height),
          dstOffset = IntOffset(rightX, 0),
          dstSize = IntSize(barWInt, chInt),
          alpha = 0.85f,
        )
        // Soft vignette so glow fades smoothly into the outer screen edges and video border
        drawRect(
          brush = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0.45f),
            0.72f to Color.Black.copy(alpha = 0.14f),
            1f to Color.Black.copy(alpha = 0.30f),
            startX = 0f,
            endX = barW,
          ),
          topLeft = Offset.Zero,
          size = Size(barW, ch),
        )
        drawRect(
          brush = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0.30f),
            0.28f to Color.Black.copy(alpha = 0.14f),
            1f to Color.Black.copy(alpha = 0.45f),
            startX = cw - barW,
            endX = cw,
          ),
          topLeft = Offset(cw - barW, 0f),
          size = Size(barW, ch),
        )
      } else if (videoAspect > containerAspect + 0.02) {
        // Top & bottom letterbox bars (e.g. 16:9 or 21:9 video in portrait)
        val videoH = (cw / videoAspect).toFloat().coerceAtMost(ch)
        val barH = ((ch - videoH) / 2f).coerceAtLeast(0f)
        if (barH < 2f) return@Canvas
        val barHInt = barH.roundToInt()
        val cwInt = cw.roundToInt()
        val bottomY = (ch - barH).roundToInt()

        val halfSrcH = (imageBitmap.height / 2).coerceAtLeast(1)
        drawImage(
          image = imageBitmap,
          srcOffset = IntOffset.Zero,
          srcSize = IntSize(imageBitmap.width, halfSrcH),
          dstOffset = IntOffset(0, 0),
          dstSize = IntSize(cwInt, barHInt),
          alpha = 0.85f,
        )
        drawImage(
          image = imageBitmap,
          srcOffset = IntOffset(0, (imageBitmap.height - halfSrcH).coerceAtLeast(0)),
          srcSize = IntSize(imageBitmap.width, halfSrcH),
          dstOffset = IntOffset(0, bottomY),
          dstSize = IntSize(cwInt, barHInt),
          alpha = 0.85f,
        )
        drawRect(
          brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.45f),
            0.72f to Color.Black.copy(alpha = 0.14f),
            1f to Color.Black.copy(alpha = 0.30f),
            startY = 0f,
            endY = barH,
          ),
          topLeft = Offset.Zero,
          size = Size(cw, barH),
        )
        drawRect(
          brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.30f),
            0.28f to Color.Black.copy(alpha = 0.14f),
            1f to Color.Black.copy(alpha = 0.45f),
            startY = ch - barH,
            endY = ch,
          ),
          topLeft = Offset(0f, ch - barH),
          size = Size(cw, barH),
        )
      }
    }
  }
}

private suspend fun captureSurfaceSample(
  surfaceView: SurfaceView,
  copyHandler: Handler,
  playerManager: PlayerManager,
  videoAspect: Double,
): Bitmap? {
  val sw = surfaceView.width
  val sh = surfaceView.height
  if (sw < 16 || sh < 16 || !surfaceView.holder.surface.isValid) return null

  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    // Capture a tiny GPU-scaled copy of the SurfaceView without stalling libmpv!
    val targetW = 96
    val targetH = (targetW * sh / sw.toFloat()).roundToInt().coerceIn(32, 160)
    val fullBmp = runCatching {
      Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
    }.getOrNull() ?: return null

    val result = suspendCancellableCoroutine<Int> { cont ->
      try {
        PixelCopy.request(
          surfaceView,
          fullBmp,
          { code -> if (cont.isActive) cont.resume(code) },
          copyHandler,
        )
      } catch (_: Exception) {
        if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
      }
    }

    if (result != PixelCopy.SUCCESS) {
      if (!fullBmp.isRecycled) fullBmp.recycle()
      return null
    }

    // Crop out the black letterbox/pillarbox bars BEFORE blurring so the glow is pure video color!
    return cropActiveVideo(fullBmp, videoAspect)
  }

  // API 24-25 fallback only: gently grab a tiny bitmap off main thread.
  return withContext(Dispatchers.IO) {
    playerManager.video.grabLowResBitmap(width = 64)
  }
}

private fun cropActiveVideo(source: Bitmap, videoAspect: Double): Bitmap {
  val w = source.width
  val h = source.height
  if (w < 8 || h < 8 || videoAspect <= 0.01) return source
  val containerAspect = w.toDouble() / h.toDouble()
  val (cropX, cropY, cropW, cropH) = when {
    containerAspect > videoAspect + 0.02 -> {
      val vw = (h * videoAspect).roundToInt().coerceIn(4, w)
      val x = ((w - vw) / 2).coerceIn(0, w - vw)
      intArrayOf(x, 0, vw, h)
    }
    videoAspect > containerAspect + 0.02 -> {
      val vh = (w / videoAspect).roundToInt().coerceIn(4, h)
      val y = ((h - vh) / 2).coerceIn(0, h - vh)
      intArrayOf(0, y, w, vh)
    }
    else -> return source
  }
  return try {
    val cropped = Bitmap.createBitmap(source, cropX, cropY, cropW, cropH)
    if (cropped !== source && !source.isRecycled) source.recycle()
    cropped
  } catch (_: Exception) {
    source
  }
}

/**
 * Fast separable box blur in pure Kotlin for tiny ambient thumbnails (<= 96px wide).
 */
private fun fastBoxBlur(source: Bitmap, radius: Int, passes: Int): Bitmap {
  val w = source.width
  val h = source.height
  val pixels = IntArray(w * h)
  source.getPixels(pixels, 0, w, 0, 0, w, h)
  val temp = IntArray(w * h)
  val r = radius.coerceIn(1, minOf(w, h) / 2)
  val window = r * 2 + 1

  repeat(passes) {
    for (y in 0 until h) {
      val rowOffset = y * w
      var sumR = 0
      var sumG = 0
      var sumB = 0
      for (i in -r..r) {
        val px = pixels[rowOffset + i.coerceIn(0, w - 1)]
        sumR += (px shr 16) and 0xFF
        sumG += (px shr 8) and 0xFF
        sumB += px and 0xFF
      }
      for (x in 0 until w) {
        temp[rowOffset + x] = (0xFF shl 24) or
          ((sumR / window) shl 16) or
          ((sumG / window) shl 8) or
          (sumB / window)
        val removeIdx = (x - r).coerceIn(0, w - 1)
        val addIdx = (x + r + 1).coerceIn(0, w - 1)
        val pRem = pixels[rowOffset + removeIdx]
        val pAdd = pixels[rowOffset + addIdx]
        sumR += ((pAdd shr 16) and 0xFF) - ((pRem shr 16) and 0xFF)
        sumG += ((pAdd shr 8) and 0xFF) - ((pRem shr 8) and 0xFF)
        sumB += (pAdd and 0xFF) - (pRem and 0xFF)
      }
    }
    for (x in 0 until w) {
      var sumR = 0
      var sumG = 0
      var sumB = 0
      for (i in -r..r) {
        val py = temp[i.coerceIn(0, h - 1) * w + x]
        sumR += (py shr 16) and 0xFF
        sumG += (py shr 8) and 0xFF
        sumB += py and 0xFF
      }
      for (y in 0 until h) {
        pixels[y * w + x] = (0xFF shl 24) or
          ((sumR / window) shl 16) or
          ((sumG / window) shl 8) or
          (sumB / window)
        val removeIdx = (y - r).coerceIn(0, h - 1)
        val addIdx = (y + r + 1).coerceIn(0, h - 1)
        val pRem = temp[removeIdx * w + x]
        val pAdd = temp[addIdx * w + x]
        sumR += ((pAdd shr 16) and 0xFF) - ((pRem shr 16) and 0xFF)
        sumG += ((pAdd shr 8) and 0xFF) - ((pRem shr 8) and 0xFF)
        sumB += (pAdd and 0xFF) - (pRem and 0xFF)
      }
    }
  }

  return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}
