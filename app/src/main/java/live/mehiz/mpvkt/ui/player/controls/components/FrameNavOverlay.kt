package live.mehiz.mpvkt.ui.player.controls.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import live.mehiz.mpvkt.ui.player.manager.PlayerManager
import kotlin.math.roundToInt

/**
 * Distraction-free Frame Nav overlay matching the app's Material 3 color theme:
 * - Centered top frame counter ("Frame: X/Y") themed with MaterialTheme.colorScheme.primary
 * - Horizontal drag anywhere on the frame to scrub frame-by-frame across the entire video
 * - Sleek compact frame scrubber slider for quick jumping across the whole video
 * - Bottom-right floating pill: << (prev frame), Camera (screenshot), >> (next frame), X (close)
 *
 * Uses lightweight on-demand frame polling ONLY while open (zero overhead during normal playback).
 */
@Composable
fun FrameNavOverlay(
  playerManager: PlayerManager,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()
  val video = playerManager.video
  val mediaTitle by playerManager.playback.mediaTitle.collectAsState()

  var totalFrames by remember { mutableIntStateOf(video.readTotalFrameCount()) }
  var displayFrame by remember { mutableIntStateOf(video.readCurrentFrameNumber(totalFrames)) }
  var isDragging by remember { mutableStateOf(false) }
  var dragAccumulator by remember { mutableFloatStateOf(0f) }
  var flashVisible by remember { mutableStateOf(false) }
  var repeatJob by remember { mutableStateOf<Job?>(null) }
  var seekDebounceJob by remember { mutableStateOf<Job?>(null) }

  // Pause and poll frame position lightly ONLY while Frame Nav is visible.
  LaunchedEffect(Unit) {
    playerManager.playback.setPaused(true)
    while (isActive) {
      val total = video.readTotalFrameCount()
      totalFrames = total
      if (!isDragging) {
        displayFrame = video.readCurrentFrameNumber(total)
      }
      delay(250L)
    }
  }

  fun scheduleFrameSeek(targetFrame: Int, immediate: Boolean = false) {
    val clamped = targetFrame.coerceIn(1, totalFrames)
    displayFrame = clamped
    seekDebounceJob?.cancel()
    seekDebounceJob = scope.launch {
      if (!immediate) delay(35L)
      video.seekToFrame(clamped, totalFrames)
    }
  }

  fun takeShot() {
    flashVisible = true
    scope.launch {
      delay(90L)
      flashVisible = false
      val res = video.takeScreenshot(context, mediaTitle, includeSubtitles = true)
      res.onSuccess { path ->
        Toast.makeText(context, "Saved: $path", Toast.LENGTH_SHORT).show()
      }.onFailure { err ->
        Toast.makeText(
          context,
          "Screenshot failed: ${err.message ?: err.javaClass.simpleName}",
          Toast.LENGTH_LONG,
        ).show()
      }
    }
  }

  fun stepOnce(forward: Boolean) {
    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    if (forward) {
      video.stepFrameForward()
      displayFrame = (displayFrame + 1).coerceAtMost(totalFrames)
    } else {
      video.stepFrameBackward()
      displayFrame = (displayFrame - 1).coerceAtLeast(1)
    }
  }

  fun startRepeat(forward: Boolean) {
    repeatJob?.cancel()
    repeatJob = scope.launch {
      stepOnce(forward)
      delay(350L)
      while (true) {
        if (forward) {
          video.stepFrameForward()
          displayFrame = (displayFrame + 1).coerceAtMost(totalFrames)
        } else {
          video.stepFrameBackward()
          displayFrame = (displayFrame - 1).coerceAtLeast(1)
        }
        delay(95L)
      }
    }
  }

  fun stopRepeat() {
    repeatJob?.cancel()
    repeatJob = null
  }

  val surfaceColor = MaterialTheme.colorScheme.surface
  val isDarkTheme = (0.299f * surfaceColor.red + 0.587f * surfaceColor.green + 0.114f * surfaceColor.blue) < 0.5f
  val accentColor = if (isDarkTheme) {
    MaterialTheme.colorScheme.primary
  } else {
    MaterialTheme.colorScheme.primaryContainer
  }
  val pillBg = Color.Black.copy(alpha = 0.72f)
  val pillBorder = BorderStroke(1.dp, accentColor.copy(alpha = 0.40f))

  Box(
    modifier = modifier
      .fillMaxSize()
      .pointerInput(totalFrames) {
        detectHorizontalDragGestures(
          onDragStart = {
            isDragging = true
            dragAccumulator = 0f
          },
          onHorizontalDrag = { _, dragAmount ->
            dragAccumulator += dragAmount
            val steps = (dragAccumulator / 12f).toInt()
            if (steps != 0) {
              dragAccumulator -= steps * 12f
              val next = (displayFrame + steps).coerceIn(1, totalFrames)
              if (next != displayFrame) {
                if (steps == 1) {
                  video.stepFrameForward()
                  displayFrame = next
                } else if (steps == -1) {
                  video.stepFrameBackward()
                  displayFrame = next
                } else {
                  scheduleFrameSeek(next)
                }
              }
            }
          },
          onDragEnd = {
            isDragging = false
            dragAccumulator = 0f
            scheduleFrameSeek(displayFrame, immediate = true)
          },
          onDragCancel = {
            isDragging = false
            dragAccumulator = 0f
          },
        )
      },
  ) {
    // Brief shutter flash when taking a screenshot
    AnimatedVisibility(
      visible = flashVisible,
      enter = fadeIn(tween(40)),
      exit = fadeOut(tween(180)),
      modifier = Modifier.fillMaxSize(),
    ) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.White.copy(alpha = 0.55f)),
      )
    }

    // Top centered frame counter matching the active app color theme
    Surface(
      shape = RoundedCornerShape(999.dp),
      color = pillBg,
      border = pillBorder,
      modifier = Modifier
        .align(Alignment.TopCenter)
        .statusBarsPadding()
        .padding(top = 18.dp),
    ) {
      Text(
        text = "Frame: $displayFrame/$totalFrames",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = accentColor,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
      )
    }

    // Bottom bar: sleek compact frame scrubber + bottom-right action pill
    Column(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (totalFrames > 1) {
          val fraction = ((displayFrame - 1).toFloat() / (totalFrames - 1).coerceAtLeast(1).toFloat())
            .coerceIn(0f, 1f)
          Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
              .weight(1f)
              .height(36.dp)
              .pointerInput(totalFrames) {
                detectTapGestures { offset ->
                  val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                  val target = (1 + (f * (totalFrames - 1))).roundToInt().coerceIn(1, totalFrames)
                  scheduleFrameSeek(target, immediate = true)
                }
              }
              .pointerInput(totalFrames) {
                detectHorizontalDragGestures(
                  onDragStart = { isDragging = true },
                  onHorizontalDrag = { change, _ ->
                    change.consume()
                    val f = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val target = (1 + (f * (totalFrames - 1))).roundToInt().coerceIn(1, totalFrames)
                    displayFrame = target
                    scheduleFrameSeek(target)
                  },
                  onDragEnd = {
                    isDragging = false
                    scheduleFrameSeek(displayFrame, immediate = true)
                  },
                  onDragCancel = { isDragging = false },
                )
              },
          ) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.28f)),
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.fillMaxWidth(),
            ) {
              if (fraction > 0f) {
                Box(
                  modifier = Modifier
                    .weight(fraction)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(accentColor),
                )
              }
              Box(
                modifier = Modifier
                  .size(14.dp)
                  .clip(CircleShape)
                  .background(accentColor),
              )
              if (fraction < 1f) {
                Box(modifier = Modifier.weight(1f - fraction))
              }
            }
          }
        } else {
          Box(modifier = Modifier.weight(1f))
        }

        // Bottom-right floating action bar: << [Camera] >> X
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = pillBg,
          border = pillBorder,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
          ) {
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .size(44.dp)
                .pointerInput(Unit) {
                  detectTapGestures(
                    onPress = {
                      startRepeat(forward = false)
                      tryAwaitRelease()
                      stopRepeat()
                    },
                  )
                },
            ) {
              Icon(
                imageVector = Icons.Rounded.FastRewind,
                contentDescription = "Previous frame",
                tint = Color.White,
                modifier = Modifier.size(26.dp),
              )
            }
            IconButton(
              onClick = ::takeShot,
              modifier = Modifier.size(44.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.PhotoCamera,
                contentDescription = "Take screenshot",
                tint = accentColor,
                modifier = Modifier.size(24.dp),
              )
            }
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .size(44.dp)
                .pointerInput(Unit) {
                  detectTapGestures(
                    onPress = {
                      startRepeat(forward = true)
                      tryAwaitRelease()
                      stopRepeat()
                    },
                  )
                },
            ) {
              Icon(
                imageVector = Icons.Rounded.FastForward,
                contentDescription = "Next frame",
                tint = Color.White,
                modifier = Modifier.size(26.dp),
              )
            }
            IconButton(
              onClick = onDismiss,
              modifier = Modifier.size(44.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close frame navigation",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
              )
            }
          }
        }
      }
    }
  }
}
