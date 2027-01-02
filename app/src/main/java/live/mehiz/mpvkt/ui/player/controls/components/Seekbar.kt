package live.mehiz.mpvkt.ui.player.controls.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.vivvvek.seeker.Seeker
import dev.vivvvek.seeker.SeekerDefaults
import dev.vivvvek.seeker.Segment
import `is`.xyz.mpv.Utils
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import live.mehiz.mpvkt.ui.player.controls.LocalPlayerButtonsClickEvent
import live.mehiz.mpvkt.ui.theme.spacing

@Composable
fun SeekbarWithTimers(
  position: Float,
  duration: Float,
  readAheadValue: Float,
  onValueChange: (Float) -> Unit,
  onValueChangeFinished: () -> Unit,
  timersInverted: Pair<Boolean, Boolean>,
  positionTimerOnClick: () -> Unit,
  durationTimerOnCLick: () -> Unit,
  chapters: ImmutableList<Segment>,
  modifier: Modifier = Modifier,
  abLoopA: Float? = null,
  abLoopB: Float? = null,
) {
  val clickEvent = LocalPlayerButtonsClickEvent.current
  val markerColor = MaterialTheme.colorScheme.tertiary
  Row(
    modifier = modifier.height(48.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
  ) {
    VideoTimer(
      value = position,
      timersInverted.first,
      onClick = {
        clickEvent()
        positionTimerOnClick()
      },
      modifier = Modifier.width(92.dp),
    )
    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
      Seeker(
        value = position.coerceIn(0f, duration),
        range = 0f..duration,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        readAheadValue = readAheadValue,
        segments = chapters
          .filter { it.start in 0f..duration }
          .let { if (it.isNotEmpty() && it[0].start != 0f) listOf(Segment("", 0f)) + it else it },
        modifier = Modifier.fillMaxWidth(),
        // Three distinct levels: played = full solid colour with the
        // thumb on it, cached-ahead = same colour at ~50% opacity
        // (greyed, noticeable, never confusable with played), uncached
        // = faint track.
        colors = SeekerDefaults.seekerColors(
          progressColor = MaterialTheme.colorScheme.primary,
          thumbColor = MaterialTheme.colorScheme.primary,
          trackColor = Color.White.copy(alpha = 0.25f),
          readAheadColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
        ),
      )
      if (duration > 0f && (abLoopA != null || abLoopB != null)) {
        Canvas(
          modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .padding(horizontal = 8.dp),
        ) {
          val w = size.width
          val ax = abLoopA?.let { (it / duration).coerceIn(0f, 1f) * w }
          val bx = abLoopB?.let { (it / duration).coerceIn(0f, 1f) * w }
          if (ax != null && bx != null) {
            val left = minOf(ax, bx)
            drawRect(
              color = markerColor.copy(alpha = 0.35f),
              topLeft = Offset(left, size.height / 2f - 4.dp.toPx()),
              size = Size((maxOf(ax, bx) - left).coerceAtLeast(2f), 8.dp.toPx()),
            )
          }
          ax?.let {
            drawRect(
              color = markerColor,
              topLeft = Offset(it - 1.5.dp.toPx(), 0f),
              size = Size(3.dp.toPx(), size.height),
            )
          }
          bx?.let {
            drawRect(
              color = markerColor,
              topLeft = Offset(it - 1.5.dp.toPx(), 0f),
              size = Size(3.dp.toPx(), size.height),
            )
          }
        }
      }
    }
    VideoTimer(
      value = if (timersInverted.second) position - duration else duration,
      isInverted = timersInverted.second,
      onClick = {
        clickEvent()
        durationTimerOnCLick()
      },
      modifier = Modifier.width(92.dp),
    )
  }
}

@Composable
fun VideoTimer(value: Float, isInverted: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
  val interactionSource = remember { MutableInteractionSource() }
  Text(
    modifier = modifier
      .fillMaxHeight()
      .clickable(
        interactionSource = interactionSource,
        indication = ripple(),
        onClick = onClick,
      )
      .wrapContentHeight(Alignment.CenterVertically),
    text = Utils.prettyTime(value.toInt(), isInverted),
    color = Color.White,
    textAlign = TextAlign.Center,
  )
}

@Preview
@Composable
private fun PreviewSeekBar() {
  SeekbarWithTimers(
    5f,
    20f,
    4f,
    {},
    {},
    Pair(false, true),
    {},
    {},
    persistentListOf<Segment>(),
  )
}
