package live.mehiz.mpvkt.ui.player.controls.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.manager.PlayerManager
import kotlin.math.roundToInt

/**
 * Draws a softly blurred ambient glow strictly inside the letterbox/pillarbox regions
 * outside the active video frame. Because it avoids altering SurfaceView Z-order or EGL
 * shaders, it works reliably with hardware decoding on Android 7-16.
 */
@Composable
fun AmbientBackdrop(
  playerManager: PlayerManager,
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
  val mirror by playerManager.video.mirror.collectAsState()
  val flipVertical by playerManager.video.flipVertical.collectAsState()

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

  // Refresh promptly when paused/seeking/flipping, and periodically while playing.
  LaunchedEffect(ambientEnabled, paused, position / 2, mirror, flipVertical) {
    while (isActive) {
      val next = withContext(Dispatchers.IO) {
        val raw = playerManager.video.grabLowResBitmap(width = 72) ?: return@withContext null
        try {
          fastBoxBlur(raw, radius = 5, passes = 2)
        } finally {
          if (!raw.isRecycled) raw.recycle()
        }
      }
      if (next != null) {
        blurredBitmap = next
      }
      if (paused) break
      delay(1200L)
    }
  }

  val bmp = blurredBitmap ?: return
  Crossfade(
    targetState = bmp,
    animationSpec = tween(durationMillis = 650),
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
        // Left & right pillarbox bars
        val videoW = (ch * videoAspect).toFloat().coerceAtMost(cw)
        val barW = ((cw - videoW) / 2f).coerceAtLeast(0f)
        if (barW < 2f) return@Canvas
        val barWInt = barW.roundToInt()
        val chInt = ch.roundToInt()
        val rightX = (cw - barW).roundToInt()

        drawImage(
          image = imageBitmap,
          dstOffset = IntOffset(0, 0),
          dstSize = IntSize(barWInt, chInt),
          alpha = 0.72f,
        )
        drawImage(
          image = imageBitmap,
          dstOffset = IntOffset(rightX, 0),
          dstSize = IntSize(barWInt, chInt),
          alpha = 0.72f,
        )
        // Subtle inner edge vignette so the video frame blends smoothly
        drawRect(
          brush = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0.42f),
            0.7f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Black.copy(alpha = 0.55f),
            startX = 0f,
            endX = barW,
          ),
          topLeft = androidx.compose.ui.geometry.Offset.Zero,
          size = androidx.compose.ui.geometry.Size(barW, ch),
        )
        drawRect(
          brush = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0.55f),
            0.3f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Black.copy(alpha = 0.42f),
            startX = cw - barW,
            endX = cw,
          ),
          topLeft = androidx.compose.ui.geometry.Offset(cw - barW, 0f),
          size = androidx.compose.ui.geometry.Size(barW, ch),
        )
      } else if (videoAspect > containerAspect + 0.02) {
        // Top & bottom letterbox bars
        val videoH = (cw / videoAspect).toFloat().coerceAtMost(ch)
        val barH = ((ch - videoH) / 2f).coerceAtLeast(0f)
        if (barH < 2f) return@Canvas
        val barHInt = barH.roundToInt()
        val cwInt = cw.roundToInt()
        val bottomY = (ch - barH).roundToInt()

        drawImage(
          image = imageBitmap,
          dstOffset = IntOffset(0, 0),
          dstSize = IntSize(cwInt, barHInt),
          alpha = 0.72f,
        )
        drawImage(
          image = imageBitmap,
          dstOffset = IntOffset(0, bottomY),
          dstSize = IntSize(cwInt, barHInt),
          alpha = 0.72f,
        )
        drawRect(
          brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.42f),
            0.7f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Black.copy(alpha = 0.55f),
            startY = 0f,
            endY = barH,
          ),
          topLeft = androidx.compose.ui.geometry.Offset.Zero,
          size = androidx.compose.ui.geometry.Size(cw, barH),
        )
        drawRect(
          brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.55f),
            0.3f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Black.copy(alpha = 0.42f),
            startY = ch - barH,
            endY = ch,
          ),
          topLeft = androidx.compose.ui.geometry.Offset(0f, ch - barH),
          size = androidx.compose.ui.geometry.Size(cw, barH),
        )
      }
    }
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
    // Horizontal pass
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
    // Vertical pass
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
