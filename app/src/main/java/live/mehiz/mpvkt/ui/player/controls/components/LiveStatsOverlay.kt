package live.mehiz.mpvkt.ui.player.controls.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `is`.xyz.mpv.MPV
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Crisp Compose stats overlay rendered above both SurfaceView and AmbientBackdrop.
 *
 * Unlike mpv's native stats.lua OSD (which paints directly into the SurfaceView and
 * therefore gets captured/flickered by Ambient sampling), this overlay stays sharp,
 * flicker-free, and readable in every combination of Ambient ON/OFF and portrait/landscape.
 */
@Composable
fun LiveStatsOverlay(
  mpv: MPV,
  visible: Boolean,
  modifier: Modifier = Modifier,
) {
  if (!visible) return
  var lines by remember { mutableStateOf<List<String>>(emptyList()) }

  LaunchedEffect(visible, mpv) {
    while (isActive) {
      if (mpv.isInitialized) {
        val vCodec = runCatching { mpv.getPropertyString("video-codec") }.getOrNull().orEmpty()
        val aCodec = runCatching { mpv.getPropertyString("audio-codec-name") }.getOrNull().orEmpty()
        val w = runCatching { mpv.getPropertyInt("video-params/w") }.getOrNull() ?: 0
        val h = runCatching { mpv.getPropertyInt("video-params/h") }.getOrNull() ?: 0
        val fps = runCatching { mpv.getPropertyDouble("estimated-vf-fps") }.getOrNull() ?: 0.0
        val containerFps = runCatching { mpv.getPropertyDouble("container-fps") }.getOrNull() ?: 0.0
        val vBitrate = runCatching { mpv.getPropertyDouble("video-bitrate") }.getOrNull() ?: 0.0
        val aBitrate = runCatching { mpv.getPropertyDouble("audio-bitrate") }.getOrNull() ?: 0.0
        val hwdec = runCatching { mpv.getPropertyString("hwdec-current") }.getOrNull().orEmpty()
        val dropped = runCatching { mpv.getPropertyInt("decoder-frame-drop-count") }.getOrNull() ?: 0
        val cacheSecs = runCatching { mpv.getPropertyDouble("demuxer-cache-duration") }.getOrNull() ?: 0.0
        val avSync = runCatching { mpv.getPropertyDouble("avsync") }.getOrNull() ?: 0.0
        val speed = runCatching { mpv.getPropertyDouble("speed") }.getOrNull() ?: 1.0

        val resLine = if (w > 0 && h > 0) "${w}x${h}" else "—"
        val fpsText = String.format(Locale.US, "%.2f / %.2f fps", fps, containerFps)
        val brText = buildString {
          if (vBitrate > 0) append(String.format(Locale.US, "V: %.1f Mbps", vBitrate / 1_000_000.0))
          if (aBitrate > 0) {
            if (isNotEmpty()) append(" · ")
            append(String.format(Locale.US, "A: %.0f kbps", aBitrate / 1000.0))
          }
          if (isEmpty()) append("Bitrate: —")
        }
        lines = listOf(
          "Video: $resLine · ${vCodec.ifBlank { "—" }} · ${hwdec.ifBlank { "sw" }}",
          "FPS: $fpsText · Speed: ${String.format(Locale.US, "%.2fx", speed)}",
          "Bitrate: $brText",
          "Audio: ${aCodec.ifBlank { "—" }} · Dropped: $dropped",
          String.format(Locale.US, "Cache: %.1fs · A/V: %+.0fms", cacheSecs, avSync * 1000.0),
        )
      }
      delay(650L)
    }
  }

  if (lines.isEmpty()) return
  Surface(
    modifier = modifier.padding(12.dp),
    shape = RoundedCornerShape(10.dp),
    color = Color.Black.copy(alpha = 0.72f),
    contentColor = Color.White,
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      lines.forEachIndexed { idx, line ->
        Text(
          text = line,
          fontSize = 11.sp,
          lineHeight = 14.sp,
          fontFamily = FontFamily.Monospace,
          color = if (idx == 0) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.92f),
          maxLines = 1,
        )
      }
    }
  }
}
