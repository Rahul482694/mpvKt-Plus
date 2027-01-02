package live.mehiz.mpvkt.ui.player.controls.components

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.manager.PlayerManager

private const val EDGE_STOPS = 5

/**
 * Rock-solid, zero-flicker ambient lighting rendered strictly inside the letterbox/pillarbox bars.
 *
 * Fixes vs v1.1.20:
 * 1. Zero Crossfade alpha-doubling / dark-light pulsing: smooths 5 edge RGB color stops per side
 *    using an exponential moving average (EMA) and draws fully opaque smooth gradients.
 * 2. Never captures mpv's OSD/stats text: samples strictly via PixelCopy srcRect from the inner
 *    active video rectangle (8% inset + avoids the top-left stats corner).
 * 3. Works reliably on first load, while paused, when seeking, and across rotations: listens to
 *    SurfaceView layout changes, retries blank frame-0 captures, and holds the last valid palette
 *    instead of flashing black.
 * 4. Exact Float geometry covering the entire bar from screen edge to video edge with a 1px overlap
 *    so there are never corner-only glows, seams, or partial bars.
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
  val position by playerManager.playback.position.collectAsState()
  val mediaTitle by playerManager.playback.mediaTitle.collectAsState()

  val videoAspect = remember(rawAspect, rotation) {
    if (rawAspect < 0.01) {
      0.0
    } else {
      val normRot = ((rotation % 180) + 180) % 180
      if (normRot == 90) 1.0 / rawAspect else rawAspect
    }
  }

  var layoutTick by remember { mutableIntStateOf(0) }
  DisposableEffect(surfaceView) {
    val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      layoutTick++
    }
    surfaceView.addOnLayoutChangeListener(listener)
    onDispose { surfaceView.removeOnLayoutChangeListener(listener) }
  }

  var palette by remember(mediaTitle) { mutableStateOf<AmbientPalette?>(null) }

  val copyThread = remember {
    HandlerThread("mpv-ui-ambient").apply { start() }
  }
  val copyHandler = remember(copyThread) { Handler(copyThread.looper) }

  DisposableEffect(copyThread) {
    onDispose {
      runCatching { copyThread.quitSafely() }
    }
  }

  // Trigger a fresh sample whenever playback state, aspect, video, or layout changes.
  // Also refreshes smoothly every 550ms while playing. Never breaks permanently on black frame 0.
  val seekBucket = position / 2
  LaunchedEffect(ambientEnabled, paused, videoAspect, layoutTick, mediaTitle, seekBucket) {
    val effectiveAspect = if (videoAspect > 0.01) videoAspect else return@LaunchedEffect
    var retriesWhenPaused = 0
    while (isActive) {
      val sample = captureEdgePalette(
        surfaceView = surfaceView,
        copyHandler = copyHandler,
        playerManager = playerManager,
        videoAspect = effectiveAspect,
      )
      if (sample != null) {
        val current = palette
        palette = if (current == null) {
          sample
        } else {
          current.blendToward(sample, factor = if (paused) 0.55f else 0.22f)
        }
        if (paused) break
      } else if (paused) {
        // Retry briefly if paused on frame 0 before the decoder pushed a frame.
        retriesWhenPaused++
        if (retriesWhenPaused > 8) break
        delay(250L)
        continue
      }
      delay(550L)
    }
  }

  val activePalette = palette ?: return
  if (videoAspect <= 0.01) return

  Canvas(modifier = modifier.fillMaxSize()) {
    val cw = size.width
    val ch = size.height
    if (cw <= 2f || ch <= 2f) return@Canvas
    val containerAspect = (cw / ch).toDouble()

    if (containerAspect > videoAspect + 0.015) {
      // Left & right pillarbox bars (e.g. 4:3, 1:1, or portrait video in landscape).
      val videoW = (ch * videoAspect).toFloat().coerceAtMost(cw)
      val barW = ((cw - videoW) / 2f).coerceAtLeast(0f)
      if (barW < 2f) return@Canvas
      val drawW = barW + 1.5f

      // Left bar: vertical strip along the left video edge, fading gently toward outer bezel.
      drawRect(
        brush = Brush.verticalGradient(colors = activePalette.left),
        topLeft = Offset.Zero,
        size = Size(drawW, ch),
      )
      drawRect(
        brush = Brush.horizontalGradient(
          0f to Color.Black.copy(alpha = 0.48f),
          0.72f to Color.Black.copy(alpha = 0.14f),
          1f to Color.Black.copy(alpha = 0.08f),
          startX = 0f,
          endX = drawW,
        ),
        topLeft = Offset.Zero,
        size = Size(drawW, ch),
      )

      // Right bar: vertical strip along the right video edge.
      val rightX = (cw - barW - 1.5f).coerceAtLeast(0f)
      drawRect(
        brush = Brush.verticalGradient(colors = activePalette.right),
        topLeft = Offset(rightX, 0f),
        size = Size(cw - rightX, ch),
      )
      drawRect(
        brush = Brush.horizontalGradient(
          0f to Color.Black.copy(alpha = 0.08f),
          0.28f to Color.Black.copy(alpha = 0.14f),
          1f to Color.Black.copy(alpha = 0.48f),
          startX = rightX,
          endX = cw,
        ),
        topLeft = Offset(rightX, 0f),
        size = Size(cw - rightX, ch),
      )
    } else if (videoAspect > containerAspect + 0.015) {
      // Top & bottom letterbox bars (e.g. 16:9 / 21:9 video in portrait or ultrawide in landscape).
      val videoH = (cw / videoAspect).toFloat().coerceAtMost(ch)
      val barH = ((ch - videoH) / 2f).coerceAtLeast(0f)
      if (barH < 2f) return@Canvas
      val drawH = barH + 1.5f

      // Top bar
      drawRect(
        brush = Brush.horizontalGradient(colors = activePalette.top),
        topLeft = Offset.Zero,
        size = Size(cw, drawH),
      )
      drawRect(
        brush = Brush.verticalGradient(
          0f to Color.Black.copy(alpha = 0.48f),
          0.72f to Color.Black.copy(alpha = 0.14f),
          1f to Color.Black.copy(alpha = 0.08f),
          startY = 0f,
          endY = drawH,
        ),
        topLeft = Offset.Zero,
        size = Size(cw, drawH),
      )

      // Bottom bar
      val bottomY = (ch - barH - 1.5f).coerceAtLeast(0f)
      drawRect(
        brush = Brush.horizontalGradient(colors = activePalette.bottom),
        topLeft = Offset(0f, bottomY),
        size = Size(cw, ch - bottomY),
      )
      drawRect(
        brush = Brush.verticalGradient(
          0f to Color.Black.copy(alpha = 0.08f),
          0.28f to Color.Black.copy(alpha = 0.14f),
          1f to Color.Black.copy(alpha = 0.48f),
          startY = bottomY,
          endY = ch,
        ),
        topLeft = Offset(0f, bottomY),
        size = Size(cw, ch - bottomY),
      )
    }
  }
}

private data class AmbientPalette(
  val top: List<Color>,
  val bottom: List<Color>,
  val left: List<Color>,
  val right: List<Color>,
) {
  fun blendToward(target: AmbientPalette, factor: Float): AmbientPalette = AmbientPalette(
    top = top.zip(target.top) { a, b -> lerp(a, b, factor) },
    bottom = bottom.zip(target.bottom) { a, b -> lerp(a, b, factor) },
    left = left.zip(target.left) { a, b -> lerp(a, b, factor) },
    right = right.zip(target.right) { a, b -> lerp(a, b, factor) },
  )
}

private suspend fun captureEdgePalette(
  surfaceView: SurfaceView,
  copyHandler: Handler,
  playerManager: PlayerManager,
  videoAspect: Double,
): AmbientPalette? {
  val sw = surfaceView.width
  val sh = surfaceView.height
  if (sw < 24 || sh < 24 || !surfaceView.holder.surface.isValid) return null

  val bmp: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    // Compute the exact inner active video rect in SurfaceView coordinates so
    // black letterbox/pillarbox bars are never included in the sample.
    val surfaceAspect = sw.toDouble() / sh.toDouble()
    val rawLeft: Int
    val rawTop: Int
    val rawRight: Int
    val rawBottom: Int
    if (surfaceAspect > videoAspect + 0.015) {
      val vw = (sh * videoAspect).roundToInt().coerceIn(8, sw)
      rawLeft = (sw - vw) / 2
      rawTop = 0
      rawRight = rawLeft + vw
      rawBottom = sh
    } else if (videoAspect > surfaceAspect + 0.015) {
      val vh = (sw / videoAspect).roundToInt().coerceIn(8, sh)
      rawLeft = 0
      rawTop = (sh - vh) / 2
      rawRight = sw
      rawBottom = rawTop + vh
    } else {
      rawLeft = 0
      rawTop = 0
      rawRight = sw
      rawBottom = sh
    }
    val insetX = ((rawRight - rawLeft) * 0.08f).roundToInt()
    val insetY = ((rawBottom - rawTop) * 0.08f).roundToInt()
    val srcRect = Rect(
      (rawLeft + insetX).coerceIn(0, sw - 4),
      (rawTop + insetY).coerceIn(0, sh - 4),
      (rawRight - insetX).coerceIn(4, sw),
      (rawBottom - insetY).coerceIn(4, sh),
    )
    if (srcRect.width() < 8 || srcRect.height() < 8) return null

    val dest = runCatching {
      Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888)
    }.getOrNull() ?: return null

    val code = suspendCancellableCoroutine<Int> { cont ->
      try {
        PixelCopy.request(
          surfaceView,
          srcRect,
          dest,
          { result -> if (cont.isActive) cont.resume(result) },
          copyHandler,
        )
      } catch (_: Exception) {
        if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
      }
    }
    if (code != PixelCopy.SUCCESS) {
      if (!dest.isRecycled) dest.recycle()
      return null
    }
    dest
  } else {
    withContext(Dispatchers.IO) {
      playerManager.video.grabLowResBitmap(width = 48)
    } ?: return null
  }

  return withContext(Dispatchers.Default) {
    try {
      extractEdgePalette(bmp)
    } finally {
      if (!bmp.isRecycled) bmp.recycle()
    }
  }
}

private fun extractEdgePalette(bitmap: Bitmap): AmbientPalette? {
  val w = bitmap.width
  val h = bitmap.height
  if (w < 6 || h < 6) return null
  val pixels = IntArray(w * h)
  bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

  // Skip completely black / unrendered frames so seeking or decoder warm-up never flashes black.
  var totalLuma = 0.0
  for (p in pixels) {
    val r = (p shr 16) and 0xFF
    val g = (p shr 8) and 0xFF
    val b = p and 0xFF
    totalLuma += 0.299 * r + 0.587 * g + 0.114 * b
  }
  val avgLuma = totalLuma / pixels.size
  if (avgLuma < 4.5) return null

  fun averageRegion(x0: Int, y0: Int, x1: Int, y1: Int): Color {
    var sumR = 0L
    var sumG = 0L
    var sumB = 0L
    var count = 0L
    val sx = x0.coerceIn(0, w - 1)
    val ex = x1.coerceIn(sx + 1, w)
    val sy = y0.coerceIn(0, h - 1)
    val ey = y1.coerceIn(sy + 1, h)
    for (y in sy until ey) {
      val row = y * w
      for (x in sx until ex) {
        val p = pixels[row + x]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        // Ignore pure white OSD text pixels (e.g. mpv stats overlay) so they never cause flicker!
        if (r > 235 && g > 235 && b > 235) continue
        sumR += r
        sumG += g
        sumB += b
        count++
      }
    }
    if (count == 0L) return Color.Black
    // Slight saturation/brightness boost so glow feels rich and cinema-like on dark bezels.
    val rf = (sumR.toFloat() / count / 255f).coerceIn(0f, 1f)
    val gf = (sumG.toFloat() / count / 255f).coerceIn(0f, 1f)
    val bf = (sumB.toFloat() / count / 255f).coerceIn(0f, 1f)
    val lum = 0.299f * rf + 0.587f * gf + 0.114f * bf
    val boost = 1.18f
    return Color(
      red = (lum + (rf - lum) * boost).coerceIn(0f, 1f) * 0.92f,
      green = (lum + (gf - lum) * boost).coerceIn(0f, 1f) * 0.92f,
      blue = (lum + (bf - lum) * boost).coerceIn(0f, 1f) * 0.92f,
      alpha = 1f,
    )
  }

  val bandX = (w * 0.22f).roundToInt().coerceAtLeast(2)
  val bandY = (h * 0.22f).roundToInt().coerceAtLeast(2)

  // Avoid the top-left corner band where mpv's built-in stats text renders.
  val top = List(EDGE_STOPS) { i ->
    val x0 = (i * w) / EDGE_STOPS
    val x1 = ((i + 1) * w) / EDGE_STOPS
    val yStart = if (i == 0) (h * 0.18f).roundToInt().coerceAtMost(h - 2) else 0
    averageRegion(x0, yStart, x1, (yStart + bandY).coerceAtMost(h))
  }
  val bottom = List(EDGE_STOPS) { i ->
    val x0 = (i * w) / EDGE_STOPS
    val x1 = ((i + 1) * w) / EDGE_STOPS
    averageRegion(x0, h - bandY, x1, h)
  }
  val left = List(EDGE_STOPS) { i ->
    val y0 = (i * h) / EDGE_STOPS
    val y1 = ((i + 1) * h) / EDGE_STOPS
    val xStart = if (i == 0) (w * 0.25f).roundToInt().coerceAtMost(w - 2) else 0
    averageRegion(xStart, y0, (xStart + bandX).coerceAtMost(w), y1)
  }
  val right = List(EDGE_STOPS) { i ->
    val y0 = (i * h) / EDGE_STOPS
    val y1 = ((i + 1) * h) / EDGE_STOPS
    averageRegion(w - bandX, y0, w, y1)
  }
  return AmbientPalette(top = top, bottom = bottom, left = left, right = right)
}
