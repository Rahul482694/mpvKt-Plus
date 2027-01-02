package live.mehiz.mpvkt.ui.player.controls.components.sheets

import android.text.format.DateUtils
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.KeyboardAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.collections.immutable.ImmutableList
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.entities.CustomButtonEntity
import live.mehiz.mpvkt.preferences.AudioChannels
import live.mehiz.mpvkt.presentation.components.PlayerSheet
import live.mehiz.mpvkt.ui.theme.spacing

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun MoreSheet(
  backgroundPlayback: Boolean,
  statisticsPage: Int,
  audioChannels: AudioChannels,
  remainingTime: Int,
  mirror: Boolean,
  flipVertical: Boolean,
  ambientMode: Boolean,
  onStartTimer: (Int) -> Unit,
  onBackgroundPlaybackChange: (Boolean) -> Unit,
  onStatisticsPageChange: (Int) -> Unit,
  onCustomButtonClick: (CustomButtonEntity) -> Unit,
  onCustomButtonLongClick: (CustomButtonEntity) -> Unit,
  onAudioChannelsChange: (AudioChannels) -> Unit,
  onOpenFrameNav: () -> Unit,
  onToggleMirror: () -> Unit,
  onToggleFlipVertical: () -> Unit,
  onToggleAmbientMode: () -> Unit,
  onTakeScreenshot: () -> Unit,
  onDismissRequest: () -> Unit,
  onEnterFiltersPanel: () -> Unit,
  customButtons: ImmutableList<CustomButtonEntity>,
  modifier: Modifier = Modifier,
  abLoopActive: Boolean = false,
  abLoopLabel: String = "A-B Loop",
  onToggleAbLoop: () -> Unit = {},
) {
  PlayerSheet(
    onDismissRequest,
    modifier,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(MaterialTheme.spacing.medium)
        .verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(id = R.string.player_sheets_more_title),
          style = MaterialTheme.typography.headlineMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false),
        )
        Row(
          modifier = Modifier.horizontalScroll(rememberScrollState()),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconToggleButton(
            checked = backgroundPlayback,
            onCheckedChange = onBackgroundPlaybackChange,
          ) {
            Icon(
              if (backgroundPlayback) Icons.Default.Headset else Icons.Default.HeadsetOff,
              contentDescription = stringResource(R.string.pref_enable_background_playback),
            )
          }
          var isSleepTimerDialogShown by remember { mutableStateOf(false) }
          TextButton(onClick = { isSleepTimerDialogShown = true }) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
            ) {
              Icon(imageVector = Icons.Outlined.Timer, contentDescription = null)
              Text(
                text =
                if (remainingTime == 0) {
                  stringResource(R.string.timer_title)
                } else {
                  stringResource(
                    R.string.timer_remaining,
                    DateUtils.formatElapsedTime(remainingTime.toLong()),
                  )
                },
                maxLines = 1,
                softWrap = false,
              )
              if (isSleepTimerDialogShown) {
                TimePickerDialog(
                  remainingTime = remainingTime,
                  onDismissRequest = { isSleepTimerDialogShown = false },
                  onTimeSelect = onStartTimer,
                )
              }
            }
          }
          TextButton(onClick = onEnterFiltersPanel) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
            ) {
              Icon(imageVector = Icons.Default.Tune, contentDescription = null)
              Text(
                text = stringResource(id = R.string.player_sheets_filters_title),
                maxLines = 1,
                softWrap = false,
              )
            }
          }
        }
      }

      // Quick tools grid: Frame Nav, Mirror, Flip Vert, Ambient, Screenshot
      Text(
        text = "Tools",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
      ) {
        MoreToolTile(
          label = "Frame Nav",
          icon = Icons.Outlined.Camera,
          active = false,
          onClick = {
            onDismissRequest()
            onOpenFrameNav()
          },
        )
        MoreToolTile(
          label = "Mirror",
          icon = Icons.Outlined.Flip,
          active = mirror,
          onClick = onToggleMirror,
        )
        MoreToolTile(
          label = "Flip Vert",
          icon = Icons.Outlined.Flip,
          iconRotation = 90f,
          active = flipVertical,
          onClick = onToggleFlipVertical,
        )
        MoreToolTile(
          label = "Ambient",
          icon = Icons.Outlined.BlurOn,
          active = ambientMode,
          onClick = onToggleAmbientMode,
        )
        MoreToolTile(
          label = "Screenshot",
          icon = Icons.Outlined.PhotoCamera,
          active = false,
          onClick = {
            onDismissRequest()
            onTakeScreenshot()
          },
        )
        MoreToolTile(
          label = abLoopLabel,
          icon = Icons.Outlined.Repeat,
          active = abLoopActive,
          onClick = onToggleAbLoop,
        )
      }

      Text(stringResource(R.string.player_sheets_stats_page_title))
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
      ) {
        items(6) { page ->
          FilterChip(
            label = {
              Text(
                stringResource(
                  if (page == 0) R.string.player_sheets_tracks_off else R.string.player_sheets_stats_page_chip,
                  page,
                ),
              )
            },
            onClick = { onStatisticsPageChange(page) },
            selected = statisticsPage == page,
          )
        }
      }

      if (customButtons.isNotEmpty()) {
        Text(text = stringResource(id = R.string.player_sheets_custom_buttons_title))
        FlowRow(
          verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.small),
          horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
          maxItemsInEachRow = Int.MAX_VALUE,
        ) {
          customButtons.forEach { button ->

            val inputChipInteractionSource = remember { MutableInteractionSource() }

            Box {
              FilterChip(
                onClick = {},
                label = { Text(text = button.title) },
                selected = false,
                interactionSource = inputChipInteractionSource,
              )
              Box(
                modifier = Modifier
                  .matchParentSize()
                  .combinedClickable(
                    onClick = { onCustomButtonClick(button) },
                    onLongClick = { onCustomButtonLongClick(button) },
                    interactionSource = inputChipInteractionSource,
                    indication = null,
                  ),
              )
            }
          }
        }
      }
      Text(text = stringResource(id = R.string.pref_audio_channels))
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
      ) {
        items(AudioChannels.entries) {
          FilterChip(
            selected = audioChannels == it,
            onClick = { onAudioChannelsChange(it) },
            label = { Text(text = stringResource(id = it.title)) },
          )
        }
      }
    }
  }
}

@Composable
private fun MoreToolTile(
  label: String,
  icon: ImageVector,
  active: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  iconRotation: Float = 0f,
) {
  val containerColor = if (active) {
    MaterialTheme.colorScheme.primaryContainer
  } else {
    MaterialTheme.colorScheme.surfaceContainerHigh
  }
  val contentColor = if (active) {
    MaterialTheme.colorScheme.onPrimaryContainer
  } else {
    MaterialTheme.colorScheme.onSurface
  }
  val border = if (active) {
    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
  } else {
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
  }
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(14.dp),
    color = containerColor,
    contentColor = contentColor,
    border = border,
    modifier = modifier,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        modifier = Modifier
          .size(20.dp)
          .graphicsLayer { rotationZ = iconRotation },
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        softWrap = false,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerDialog(
  onDismissRequest: () -> Unit,
  onTimeSelect: (Int) -> Unit,
  modifier: Modifier = Modifier,
  remainingTime: Int = 0,
) {
  Dialog(
    onDismissRequest = onDismissRequest,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      modifier = modifier.padding(MaterialTheme.spacing.medium),
    ) {
      Column(
        modifier = Modifier
          .verticalScroll(rememberScrollState())
          .width(IntrinsicSize.Max)
          .animateContentSize()
          .padding(MaterialTheme.spacing.medium),
      ) {
        var currentLayoutType by rememberSaveable { mutableIntStateOf(0) }
        Text(
          text = stringResource(
            id = if (currentLayoutType == 1) {
              R.string.timer_picker_pick_time
            } else {
              R.string.timer_picker_enter_timer
            },
          ),
        )

        val state = rememberTimePickerState(
          remainingTime / 3600,
          (remainingTime % 3600) / 60,
          is24Hour = true,
        )
        Box(
          contentAlignment = Alignment.Center,
        ) {
          if (currentLayoutType == 1) {
            TimePicker(state = state)
          } else {
            TimeInput(state = state)
          }
        }
        Row(
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          IconButton(onClick = { currentLayoutType = if (currentLayoutType == 0) 1 else 0 }) {
            Icon(
              imageVector = if (currentLayoutType == 0) Icons.Outlined.Schedule else Icons.Default.KeyboardAlt,
              contentDescription = null,
            )
          }
          Row {
            TextButton(onClick = onDismissRequest) {
              Text(stringResource(id = R.string.generic_cancel))
            }
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
              onClick = {
                onTimeSelect(state.hour * 3600 + state.minute * 60)
                onDismissRequest()
              },
            ) {
              Text(stringResource(id = R.string.generic_ok))
            }
          }
        }
      }
    }
  }
}
