package live.mehiz.mpvkt.ui.player.controls

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.content.Intent
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.constraintlayout.compose.Dimension
import dev.vivvvek.seeker.Segment
import `is`.xyz.mpv.Utils
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.preferences.preference.minusAssign
import live.mehiz.mpvkt.preferences.preference.plusAssign
import live.mehiz.mpvkt.queue.PlaybackQueue
import live.mehiz.mpvkt.queue.QueueItem
import live.mehiz.mpvkt.skip.SkipKind
import live.mehiz.mpvkt.skip.SkipSegment
import live.mehiz.mpvkt.skip.SkipTimingsResolver
import live.mehiz.mpvkt.torrent.TorrentStreamEngine
import live.mehiz.mpvkt.ui.custombuttons.getButtons
import live.mehiz.mpvkt.ui.download.DownloadCustomizeDialog
import live.mehiz.mpvkt.ui.home.HomeScreen
import live.mehiz.mpvkt.ui.home.YtDlpResolver
import live.mehiz.mpvkt.ui.home.maxHeight
import live.mehiz.mpvkt.ui.home.needsYtDlp
import live.mehiz.mpvkt.ui.home.playerIntent
import live.mehiz.mpvkt.ui.home.setMaxHeight
import live.mehiz.mpvkt.ui.player.Decoder
import live.mehiz.mpvkt.ui.player.Panels
import live.mehiz.mpvkt.ui.player.PlayerActivity
import live.mehiz.mpvkt.ui.player.PlayerUpdates
import live.mehiz.mpvkt.ui.player.PlayerViewModel
import live.mehiz.mpvkt.ui.player.Sheets
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.controls.components.BrightnessSlider
import live.mehiz.mpvkt.ui.player.controls.components.ControlsButton
import live.mehiz.mpvkt.ui.player.controls.components.MultipleSpeedPlayerUpdate
import live.mehiz.mpvkt.ui.player.controls.components.SeekbarWithTimers
import live.mehiz.mpvkt.ui.player.controls.components.TextPlayerUpdate
import live.mehiz.mpvkt.ui.player.controls.components.ThumbnailPreview
import live.mehiz.mpvkt.ui.player.controls.components.VolumeSlider
import live.mehiz.mpvkt.ui.player.controls.components.panels.SubColorType
import live.mehiz.mpvkt.ui.player.controls.components.sheets.QueuePickerSheet
import live.mehiz.mpvkt.ui.player.controls.components.sheets.toFixed
import live.mehiz.mpvkt.ui.theme.playerRippleConfiguration
import live.mehiz.mpvkt.ui.theme.spacing
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

@Suppress("CompositionLocalAllowlist")
val LocalPlayerButtonsClickEvent = staticCompositionLocalOf { {} }

@Composable
@Suppress("CyclomaticComplexMethod", "ViewModelForwarding")
fun PlayerControls(viewModel: PlayerViewModel, onBackPress: () -> Unit, modifier: Modifier = Modifier) {
  val spacing = MaterialTheme.spacing
  val playerPreferences = App.graph.playerPreferences
  val audioPreferences = App.graph.audioPreferences
  val playerManager = viewModel.playerManager
  val playback = playerManager.playback
  val interactionSource = remember { MutableInteractionSource() }
  val controlsShown by viewModel.controlsShown.collectAsState()
  val areControlsLocked by viewModel.areControlsLocked.collectAsState()
  val seekBarShown by viewModel.seekBarShown.collectAsState()
  val pausedForCache by playback.pausedForCache.collectAsState()
  val paused by playback.paused.collectAsState()
  val duration by playback.duration.collectAsState()
  val position by playback.position.collectAsState()
  val playbackSpeed by playback.speed.collectAsState()
  val gestureSeekAmount by viewModel.gestureSeekAmount.collectAsState()
  val doubleTapSeekAmount by viewModel.doubleTapSeekAmount.collectAsState()
  val showDoubleTapOvals by playerPreferences.showDoubleTapOvals.collectAsState()
  val showSeekIcon by playerPreferences.showSeekIcon.collectAsState()
  val showSeekTime by playerPreferences.showSeekTimeWhileSeeking.collectAsState()
  var seekbarDragPosition by remember { mutableStateOf<Float?>(null) }
  val gestureSeekPosition = gestureSeekAmount?.let { (it.first + it.second).toFloat() }
  val seekPreviewPosition = seekbarDragPosition ?: gestureSeekPosition
  val thumbnailer = playerManager.thumbnailer
  val thumbnailAspect by thumbnailer.aspect.collectAsState()
  LaunchedEffect(seekPreviewPosition) { thumbnailer.request(seekPreviewPosition?.roundToInt()) }
  var resetControls by remember { mutableStateOf(true) }
  val seekText by viewModel.seekText.collectAsState()
  val currentChapter by playback.chapter.collectAsState()
  val decoder by playerManager.video.decoder.collectAsState()
  val playerTimeToDisappear by playerPreferences.playerTimeToDisappear.collectAsState()
  val chapters by playback.chapters.collectAsState()
  val eofReached by playback.eofReached.collectAsState()
  val abLoopA by playerManager.video.abLoopA.collectAsState()
  val abLoopB by playerManager.video.abLoopB.collectAsState()
  val autoNextEnabled by playerPreferences.autoNextEpisode.collectAsState()
  val skipIntroEnabled by playerPreferences.skipIntroOutro.collectAsState()
  val context = LocalContext.current
  val hostActivity = LocalActivity.current
  val currentUriString = hostActivity?.intent?.dataString
  val originalUrlExtra = hostActivity?.intent?.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)
  val isTorrentIntent = hostActivity?.intent?.getBooleanExtra(HomeScreen.EXTRA_IS_TORRENT, false) == true
  val isPrivateIntent = hostActivity?.intent?.getBooleanExtra(HomeScreen.EXTRA_IS_PRIVATE, false) == true
  val mediaTitleForFeatures by playback.mediaTitle.collectAsState()

  LaunchedEffect(Unit) { PlaybackQueue.ensureLoaded(context) }
  val queueItems by PlaybackQueue.items.collectAsState()
  var showQueueSheet by remember { mutableStateOf(false) }
  var showDownloadDialog by remember { mutableStateOf(false) }

  var nextItem by remember { mutableStateOf<QueueItem?>(null) }
  var prevItem by remember { mutableStateOf<QueueItem?>(null) }
  var autoNextCancelled by remember(currentUriString) { mutableStateOf(false) }
  var eofHandledFor by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(currentUriString, queueItems, autoNextEnabled, isPrivateIntent) {
    if (isPrivateIntent) {
      nextItem = null
      prevItem = null
      return@LaunchedEffect
    }
    val qNext = PlaybackQueue.nextInQueue(currentUriString)
    val qPrev = PlaybackQueue.prevInQueue(currentUriString)
    if (qNext != null || qPrev != null || !autoNextEnabled) {
      nextItem = qNext
      prevItem = qPrev
    } else {
      val (fPrev, fNext) = withContext(Dispatchers.IO) {
        PlaybackQueue.neighborInFolder(context, currentUriString, -1) to
          PlaybackQueue.neighborInFolder(context, currentUriString, +1)
      }
      prevItem = fPrev
      nextItem = fNext
    }
  }

  fun playQueueItem(item: QueueItem) {
    val i = Intent(Intent.ACTION_VIEW, PlaybackQueue.toUri(item)).apply {
      setClass(context, PlayerActivity::class.java)
      putExtra("title", item.title)
    }
    context.startActivity(i)
  }

  LaunchedEffect(eofReached, nextItem, autoNextCancelled, currentUriString) {
    if (!eofReached || currentUriString == null || eofHandledFor == currentUriString) return@LaunchedEffect
    eofHandledFor = currentUriString
    val target = nextItem
    if (target != null && !autoNextCancelled) {
      playQueueItem(target)
    } else if (playerPreferences.closeAfterReachingEndOfVideo.get()) {
      onBackPress()
    }
  }

  // Netflix-style automatic Skip Intro / Recap / Outro button (never auto-skips).
  var skipSegments by remember(currentUriString, mediaTitleForFeatures) { mutableStateOf<List<SkipSegment>>(emptyList()) }
  LaunchedEffect(skipIntroEnabled, mediaTitleForFeatures, chapters, duration, isPrivateIntent) {
    if (!skipIntroEnabled || isPrivateIntent || duration <= 10) {
      skipSegments = emptyList()
      return@LaunchedEffect
    }
    skipSegments = SkipTimingsResolver.resolve(
      context = context,
      mediaTitle = mediaTitleForFeatures,
      chapters = chapters,
      durationSec = duration.toDouble(),
      json = App.graph.json,
    )
  }
  val activeSkipSegment = remember(skipSegments, position, skipIntroEnabled) {
    if (!skipIntroEnabled) null
    else skipSegments.firstOrNull { position.toDouble() in it.startSec..<it.endSec }
  }
  var skipAutoVisible by remember { mutableStateOf(false) }
  var lastEnteredSkipKey by remember(currentUriString) { mutableStateOf<String?>(null) }
  LaunchedEffect(activeSkipSegment) {
    if (activeSkipSegment == null) {
      skipAutoVisible = false
      lastEnteredSkipKey = null
    } else {
      val key = "${activeSkipSegment.kind.name}:${activeSkipSegment.startSec}"
      if (key != lastEnteredSkipKey) {
        lastEnteredSkipKey = key
        skipAutoVisible = true
        delay(3000)
        skipAutoVisible = false
      }
    }
  }
  val onOpenSheet: (Sheets) -> Unit = {
    viewModel.sheetShown.update { _ -> it }
    if (it == Sheets.None) {
      viewModel.showControls()
    } else {
      viewModel.hideControls()
      viewModel.panelShown.update { Panels.None }
    }
  }
  val onOpenPanel: (Panels) -> Unit = {
    viewModel.panelShown.update { _ -> it }
    if (it == Panels.None) {
      viewModel.showControls()
    } else {
      viewModel.hideControls()
      viewModel.sheetShown.update { Sheets.None }
    }
  }
  val customButton by viewModel.primaryButton.collectAsState()

  LaunchedEffect(
    controlsShown,
    paused,
    seekbarDragPosition,
    resetControls,
  ) {
    if (controlsShown && !paused && seekbarDragPosition == null) {
      delay(playerTimeToDisappear.toLong().milliseconds)
      viewModel.hideControls()
    }
  }
  val transparentOverlay by animateFloatAsState(
    if (controlsShown && !areControlsLocked) .8f else 0f,
    animationSpec = playerControlsExitAnimationSpec(),
    label = "controls_transparent_overlay",
  )
  GestureHandler(
    viewModel = viewModel,
    interactionSource = interactionSource,
  )
  DoubleTapToSeekOvals(doubleTapSeekAmount, seekText, showDoubleTapOvals, showSeekIcon, showSeekTime, interactionSource)
  CompositionLocalProvider(
    LocalRippleConfiguration provides playerRippleConfiguration,
    LocalPlayerButtonsClickEvent provides { resetControls = !resetControls },
    LocalContentColor provides Color.White,
  ) {
    CompositionLocalProvider(
      LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
      ConstraintLayout(
        modifier = modifier
          .fillMaxSize()
          .background(
            Brush.verticalGradient(
              Pair(0f, Color.Black),
              Pair(.2f, Color.Transparent),
              Pair(.7f, Color.Transparent),
              Pair(1f, Color.Black),
            ),
            alpha = transparentOverlay,
          )
          .padding(horizontal = MaterialTheme.spacing.medium),
      ) {
        val (topLeftControls, topRightControls) = createRefs()
        val (volumeSlider, brightnessSlider) = createRefs()
        val unlockControlsButton = createRef()
        val (bottomRightControls, bottomLeftControls) = createRefs()
        val playerPauseButton = createRef()
        val seekbar = createRef()
        val thumbnailPreview = createRef()
        val (playerUpdates) = createRefs()
        val torrentPill = createRef()
        val actionPill = createRef()

        val isBrightnessSliderShown by viewModel.isBrightnessSliderShown.collectAsState()
        val isVolumeSliderShown by viewModel.isVolumeSliderShown.collectAsState()
        val brightness by viewModel.currentBrightness.collectAsState()
        val volume by viewModel.currentVolume.collectAsState()
        val mpvVolume by playerManager.audio.mpvVolume.collectAsState()
        val swapVolumeAndBrightness by playerPreferences.swapVolumeAndBrightness.collectAsState()
        val reduceMotion by playerPreferences.reduceMotion.collectAsState()

        LaunchedEffect(volume, mpvVolume, isVolumeSliderShown) {
          delay(2000)
          if (isVolumeSliderShown) viewModel.isVolumeSliderShown.update { false }
        }
        LaunchedEffect(brightness, isBrightnessSliderShown) {
          delay(2000)
          if (isBrightnessSliderShown) viewModel.isBrightnessSliderShown.update { false }
        }
        AnimatedVisibility(
          isBrightnessSliderShown,
          enter =
          if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) {
              if (swapVolumeAndBrightness) -it else it
            } +
              fadeIn(
                playerControlsEnterAnimationSpec(),
              )
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit =
          if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) {
              if (swapVolumeAndBrightness) -it else it
            } +
              fadeOut(
                playerControlsExitAnimationSpec(),
              )
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(brightnessSlider) {
            if (swapVolumeAndBrightness) {
              start.linkTo(parent.start, spacing.medium)
            } else {
              end.linkTo(parent.end, spacing.medium)
            }
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) { BrightnessSlider(brightness, 0f..1f) }

        AnimatedVisibility(
          isVolumeSliderShown,
          enter =
          if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) {
              if (swapVolumeAndBrightness) it else -it
            } +
              fadeIn(
                playerControlsEnterAnimationSpec(),
              )
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit =
          if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) {
              if (swapVolumeAndBrightness) it else -it
            } +
              fadeOut(
                playerControlsExitAnimationSpec(),
              )
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(volumeSlider) {
            if (swapVolumeAndBrightness) {
              end.linkTo(parent.end, spacing.medium)
            } else {
              start.linkTo(parent.start, spacing.medium)
            }
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) {
          val boostCap by audioPreferences.volumeBoostCap.collectAsState()
          val displayVolumeAsPercentage by playerPreferences.displayVolumeAsPercentage.collectAsState()
          VolumeSlider(
            volume,
            mpvVolume = mpvVolume,
            range = 0..viewModel.maxVolume,
            boostRange = if (boostCap > 0) 0..audioPreferences.volumeBoostCap.get() else null,
            displayAsPercentage = displayVolumeAsPercentage,
          )
        }
        val holdForMultipleSpeed by playerPreferences.holdForMultipleSpeed.collectAsState()
        val currentPlayerUpdate by viewModel.playerUpdate.collectAsState()
        val aspectRatio by playerManager.video.aspect.collectAsState()
        LaunchedEffect(currentPlayerUpdate, aspectRatio) {
          if (currentPlayerUpdate is PlayerUpdates.MultipleSpeed || currentPlayerUpdate is PlayerUpdates.None) {
            return@LaunchedEffect
          }
          delay(2000)
          viewModel.playerUpdate.update { PlayerUpdates.None }
        }
        AnimatedVisibility(
          currentPlayerUpdate !is PlayerUpdates.None,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.constrainAs(playerUpdates) {
            linkTo(parent.start, parent.end)
            linkTo(parent.top, parent.bottom, bias = 0.2f)
          },
        ) {
          when (currentPlayerUpdate) {
            is PlayerUpdates.MultipleSpeed -> MultipleSpeedPlayerUpdate(currentSpeed = holdForMultipleSpeed)
            is PlayerUpdates.AspectRatio -> TextPlayerUpdate(stringResource(aspectRatio.titleRes))
            is PlayerUpdates.ShowText -> TextPlayerUpdate((currentPlayerUpdate as PlayerUpdates.ShowText).value)
            else -> {}
          }
        }

        AnimatedVisibility(
          controlsShown && areControlsLocked,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.constrainAs(unlockControlsButton) {
            top.linkTo(parent.top, spacing.medium)
            start.linkTo(parent.start, spacing.medium)
          },
        ) {
          ControlsButton(
            Icons.Filled.Lock,
            onClick = { viewModel.unlockControls() },
          )
        }
        AnimatedVisibility(
          visible = ((controlsShown && !areControlsLocked) || gestureSeekAmount != null) || pausedForCache,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.constrainAs(playerPauseButton) {
            end.linkTo(parent.absoluteRight)
            start.linkTo(parent.absoluteLeft)
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) {
          val showLoadingCircle by playerPreferences.showLoadingCircle.collectAsState()
          val icon = AnimatedImageVector.animatedVectorResource(R.drawable.anim_play_to_pause)
          val interaction = remember { MutableInteractionSource() }
          when {
            gestureSeekAmount != null -> {
              Text(
                stringResource(
                  R.string.player_gesture_seek_indicator,
                  if (gestureSeekAmount!!.second >= 0) '+' else '-',
                  Utils.prettyTime(abs(gestureSeekAmount!!.second)),
                  Utils.prettyTime(gestureSeekAmount!!.first + gestureSeekAmount!!.second),
                ),
                style = MaterialTheme.typography.headlineMedium.copy(
                  shadow = Shadow(Color.Black, blurRadius = 5f),
                ),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
              )
            }

            pausedForCache && showLoadingCircle -> {
              CircularProgressIndicator(
                Modifier.size(96.dp),
                strokeWidth = 6.dp,
              )
            }

            controlsShown && !areControlsLocked -> {
              val showSwitchButtons = nextItem != null || prevItem != null
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
              ) {
                if (showSwitchButtons && prevItem != null) {
                  ControlsButton(
                    icon = Icons.Filled.SkipPrevious,
                    title = "Previous",
                    onClick = { prevItem?.let(::playQueueItem) },
                  )
                }
                Image(
                  painter = rememberAnimatedVectorPainter(icon, !paused),
                  modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .clickable(
                      interaction,
                      ripple(),
                      onClick = viewModel::pauseUnpause,
                    )
                    .padding(MaterialTheme.spacing.medium),
                  contentDescription = null,
                )
                if (showSwitchButtons && nextItem != null) {
                  ControlsButton(
                    icon = Icons.Filled.SkipNext,
                    title = "Next",
                    onClick = { nextItem?.let(::playQueueItem) },
                  )
                }
              }
            }
          }
        }
        AnimatedVisibility(
          visible = (controlsShown || seekBarShown) && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInVertically(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutVertically(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(seekbar) {
            bottom.linkTo(parent.bottom, spacing.medium)
          },
        ) {
          val invertDuration by playerPreferences.invertDuration.collectAsState()
          val readAhead by playback.readAhead.collectAsState()
          val preciseSeeking by playerPreferences.preciseSeeking.collectAsState()
          SeekbarWithTimers(
            position = seekPreviewPosition ?: position.toFloat(),
            duration = duration.toFloat(),
            readAheadValue = (position + readAhead).coerceAtMost(duration.toFloat()),
            onValueChange = { seekbarDragPosition = it },
            onValueChangeFinished = {
              seekbarDragPosition?.let { viewModel.seekTo(it.roundToInt(), preciseSeeking) }
              seekbarDragPosition = null
            },
            timersInverted = Pair(false, invertDuration),
            durationTimerOnCLick = { playerPreferences.invertDuration.set(!invertDuration) },
            positionTimerOnClick = {},
            chapters = chapters,
            abLoopA = abLoopA,
            abLoopB = abLoopB,
          )
        }
        // Netflix-style Skip Intro / Recap / Outro button OR Auto-Next episode notice near EOF.
        val nearEndTarget = if (
          nextItem != null && !autoNextCancelled && duration > 15 && position >= duration - 10 && position < duration
        ) {
          nextItem
        } else {
          null
        }
        val showSkipPill = activeSkipSegment != null && (skipAutoVisible || controlsShown) && !areControlsLocked
        AnimatedVisibility(
          visible = showSkipPill || nearEndTarget != null,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.zIndex(2f).constrainAs(actionPill) {
            bottom.linkTo(bottomRightControls.top, spacing.small)
            end.linkTo(parent.end)
          },
        ) {
          val skip = activeSkipSegment
          if (showSkipPill && skip != null) {
            val isOutroWithNext = skip.kind == SkipKind.Outro && nextItem != null
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = Color.White,
              contentColor = Color.Black,
              shadowElevation = 6.dp,
              modifier = Modifier.clickable {
                skipAutoVisible = false
                if (isOutroWithNext) {
                  nextItem?.let(::playQueueItem)
                } else {
                  viewModel.seekTo(skip.endSec.roundToInt(), true)
                }
              },
            ) {
              Text(
                text = if (isOutroWithNext) "Next Episode" else skip.kind.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
              )
            }
          } else if (nearEndTarget != null) {
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = Color.Black.copy(alpha = 0.82f),
              contentColor = Color.White,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Text(
                  text = "Next: ${nearEndTarget.title}",
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onClick = { playQueueItem(nearEndTarget) }) {
                  Text("Play", color = MaterialTheme.colorScheme.primary)
                }
                TextButton(onClick = { autoNextCancelled = true }) {
                  Text("Cancel", color = Color.White.copy(alpha = 0.85f))
                }
              }
            }
          }
        }
        ThumbnailPreview(
          thumbnailer = thumbnailer,
          visible = seekPreviewPosition != null,
          aspect = thumbnailAspect,
          position = seekPreviewPosition ?: position.toFloat(),
          duration = duration.toFloat(),
          // later siblings (bottom buttons, title...) would otherwise draw over it
          modifier = Modifier.zIndex(1f).constrainAs(thumbnailPreview) {
            bottom.linkTo(seekbar.top, spacing.small)
            start.linkTo(parent.start)
            end.linkTo(parent.end)
            width = Dimension.fillToConstraints
          },
        )
        val mediaTitle by playback.mediaTitle.collectAsState()
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { -it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { -it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(topLeftControls) {
            top.linkTo(parent.top, spacing.medium)
            start.linkTo(parent.start)
            width = Dimension.fillToConstraints
            end.linkTo(topRightControls.start)
          },
        ) {
          TopLeftPlayerControls(
            mediaTitle = mediaTitle,
            onBackClick = onBackPress,
            onTitleClick = if (!isPrivateIntent) ({ showQueueSheet = true }) else null,
          )
        }
        // Top right controls
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(topRightControls) {
            top.linkTo(parent.top, spacing.medium)
            end.linkTo(parent.end)
          },
        ) {
          val showChaptersButton by playerPreferences.showChaptersButton.collectAsState()
          // HQ only for yt-dlp content: a resolved page link (original
          // URL extra) with selectable heights. Local files and direct
          // links have no original-URL extra, so no button there.
          val topActivity = LocalActivity.current
          val originalUrl = topActivity?.intent
            ?.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)
          val hasHeights = topActivity?.intent
            ?.getIntArrayExtra(HomeScreen.EXTRA_AVAILABLE_HEIGHTS)
            ?.isNotEmpty() == true
          val isQualityVisible = originalUrl != null &&
            (hasHeights || needsYtDlp(originalUrl))
          val isDownloadVisible = !isTorrentIntent && !isPrivateIntent && (
            originalUrl != null ||
              currentUriString?.startsWith("http://", ignoreCase = true) == true ||
              currentUriString?.startsWith("https://", ignoreCase = true) == true
            )
          TopRightPlayerControls(
            decoder = decoder,
            onDecoderClick = playerManager.video::cycleDecoder,
            onDecoderLongClick = { onOpenSheet(Sheets.Decoders) },
            isChaptersVisible = showChaptersButton && chapters.isNotEmpty(),
            onChaptersClick = { onOpenSheet(Sheets.Chapters) },
            onSubtitlesClick = { onOpenSheet(Sheets.SubtitleTracks) },
            onSubtitlesLongClick = { onOpenPanel(Panels.SubtitleSettings) },
            onAudioClick = { onOpenSheet(Sheets.AudioTracks) },
            onAudioLongClick = { onOpenPanel(Panels.AudioDelay) },
            isDownloadVisible = isDownloadVisible,
            onDownloadClick = { showDownloadDialog = true },
            isQualityVisible = isQualityVisible,
            onQualityClick = { onOpenSheet(Sheets.Quality) },
            onMoreClick = { onOpenSheet(Sheets.More) },
            onMoreLongClick = { onOpenPanel(Panels.VideoFilters) },
          )
        }
        // Compact torrent streaming telemetry pill (peers, speed, buffered %).
        val torrentStats by TorrentStreamEngine.stats.collectAsState()
        val showTorrentPill = torrentStats.active && (
          (controlsShown && !areControlsLocked) ||
            torrentStats.error != null ||
            (torrentStats.bufferedPercent < 100 && torrentStats.downloadRateBps == 0L)
          )
        AnimatedVisibility(
          visible = showTorrentPill,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.constrainAs(torrentPill) {
            top.linkTo(topLeftControls.bottom, spacing.smaller)
            start.linkTo(parent.start)
            end.linkTo(parent.end)
          },
        ) {
          val isError = torrentStats.error != null
          Surface(
            shape = RoundedCornerShape(50),
            color = if (isError) {
              MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f)
            } else {
              Color.Black.copy(alpha = 0.72f)
            },
            contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else Color.White,
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              if (!isError && torrentStats.bufferedPercent < 100 && torrentStats.downloadRateBps == 0L) {
                CircularProgressIndicator(
                  modifier = Modifier.size(12.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.primary,
                )
              } else {
                Box(
                  modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                      if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    ),
                )
              }
              val pillText = if (isError) {
                torrentStats.error!!
              } else {
                val speed = formatTorrentSpeed(torrentStats.downloadRateBps)
                val peersLabel = "${torrentStats.peers} ${if (torrentStats.peers == 1) "peer" else "peers"}"
                "$peersLabel · $speed · ${torrentStats.bufferedPercent}% buffered"
              }
              Text(
                text = pillText,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
        // Bottom right controls
        val customButtonTitle by viewModel.primaryButtonTitle.collectAsState()
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(bottomRightControls) {
            bottom.linkTo(seekbar.top)
            end.linkTo(seekbar.end)
          },
        ) {
          val activity = LocalActivity.current!! as PlayerActivity
          BottomRightPlayerControls(
            customButton = customButton,
            customButtonTitle = customButtonTitle,
            isPipAvailable = activity.isPipSupported,
            onPipClick = {
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activity.enterPictureInPictureMode(activity.createPipParams())
              } else {
                activity.enterPictureInPictureMode()
              }
            },
            onCustomButtonClick = { customButton?.let(playerManager::runCustomButton) },
            onCustomButtonLongClick = { customButton?.let { playerManager.runCustomButton(it, longPress = true) } },
            onAspectClick = {
              viewModel.changeVideoAspect(
                when (aspectRatio) {
                  VideoAspect.Fit -> VideoAspect.Stretch
                  VideoAspect.Stretch -> VideoAspect.Crop
                  VideoAspect.Crop -> VideoAspect.Fit
                },
              )
            },
          )
        }
        // Bottom left controls
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { -it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { -it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(bottomLeftControls) {
            bottom.linkTo(seekbar.top)
            start.linkTo(seekbar.start)
            width = Dimension.fillToConstraints
            end.linkTo(bottomRightControls.start)
          },
        ) {
          val showChapterIndicator by playerPreferences.currentChaptersIndicator.collectAsState()
          BottomLeftPlayerControls(
            playbackSpeed = playbackSpeed,
            showChapterIndicator = showChapterIndicator,
            currentChapter = chapters.getOrNull(currentChapter),
            onLockControls = viewModel::lockControls,
            onCycleRotation = viewModel::cycleScreenRotations,
            onPlaybackSpeedChange = {
              playback.setSpeed(it)
              playback.setDefaultSpeed(it)
            },
            onOpenSheet = onOpenSheet,
          )
        }
      }
    }
    PlayerSheetsHost(viewModel, chapters, currentChapter, decoder, playbackSpeed, onOpenSheet, onOpenPanel)
    PlayerPanelsHost(viewModel, onOpenPanel)
    if (showQueueSheet) {
      QueuePickerSheet(
        currentUriString = currentUriString,
        onPlayItem = { item ->
          showQueueSheet = false
          playQueueItem(item)
        },
        onDismissRequest = { showQueueSheet = false },
      )
    }
    if (showDownloadDialog) {
      val downloadUrl = originalUrlExtra ?: currentUriString.orEmpty()
      if (downloadUrl.isNotBlank()) {
        DownloadCustomizeDialog(
          url = downloadUrl,
          suggestedTitle = mediaTitleForFeatures.takeIf(String::isNotBlank),
          onDismiss = { showDownloadDialog = false },
        )
      }
    }
  }
}

@Composable
@Suppress("ViewModelForwarding")
private fun PlayerSheetsHost(
  viewModel: PlayerViewModel,
  chapters: ImmutableList<Segment>,
  currentChapter: Int,
  decoder: Decoder,
  playbackSpeed: Float,
  onOpenSheet: (Sheets) -> Unit,
  onOpenPanel: (Panels) -> Unit,
) {
  val playerPreferences = App.graph.playerPreferences
  val playerManager = viewModel.playerManager
  val sheetShown by viewModel.sheetShown.collectAsState()
  val mediaTitle by playerManager.playback.mediaTitle.collectAsState()
  val subtitles by playerManager.tracks.subtitles.collectAsState()
  val audioTracks by playerManager.tracks.audio.collectAsState()
  val videoTracks by playerManager.tracks.video.collectAsState()
  val activity = LocalActivity.current
  val context = androidx.compose.ui.platform.LocalContext.current
  val qualityScope = rememberCoroutineScope()
  var qualitySwitching by remember { mutableStateOf(false) }
  val originalUrl = activity?.intent?.getStringExtra(HomeScreen.EXTRA_ORIGINAL_URL)
  val intentHeight = activity?.intent
    ?.getIntExtra(HomeScreen.EXTRA_QUALITY_HEIGHT, 0)?.takeIf { it > 0 }
  val trackHeight = videoTracks.firstOrNull { it.isSelected }?.let { track ->
    val w = track.demuxW ?: 0
    val h = track.demuxH ?: 0
    when {
      w > 0 && h > 0 -> minOf(w, h).toInt()
      h > 0 -> h.toInt()
      else -> null
    }
  }
  val availableHeights = activity?.intent
    ?.getIntArrayExtra(HomeScreen.EXTRA_AVAILABLE_HEIGHTS)?.toList()
    ?.takeIf { it.isNotEmpty() }
    ?: if (originalUrl != null && needsYtDlp(originalUrl)) {
      listOf(144, 240, 360, 480, 720, 1080, 1440, 2160)
    } else {
      emptyList()
    }
  val isNetworkSource = originalUrl != null ||
    activity?.intent?.dataString?.startsWith("http") == true
  fun switchQuality(height: Int) {
    val url = originalUrl ?: return
    if (qualitySwitching) return
    qualitySwitching = true
    val positionSeconds = playerManager.playback.position.value
    val wasPaused = playerManager.playback.paused.value
    android.widget.Toast.makeText(
      context, "Switching to ${height}p…", android.widget.Toast.LENGTH_SHORT,
    ).show()
    qualityScope.launch {
      try {
        val resolved = YtDlpResolver().resolve(
          context, url, maxHeightOverride = height,
        )
        setMaxHeight(context, height)
        val intent = playerIntent(
          context,
          url,
          resolved,
          positionSeconds,
          preferredAudioLanguage =
            audioTracks.firstOrNull { it.selected == true }?.lang,
          preferredAudioTitle =
            audioTracks.firstOrNull { it.selected == true }?.title,
        )
        if (wasPaused) intent.putExtra(HomeScreen.EXTRA_START_PAUSED, true)
        // singleTask PlayerActivity: onNewIntent reloads in place,
        // keeping the service, position and saved track choices.
        context.startActivity(intent)
        onOpenSheet(Sheets.None)
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: Exception) {
        android.widget.Toast.makeText(
          context,
          "Quality switch failed, keeping current stream: " +
            (e.message ?: e.javaClass.simpleName),
          android.widget.Toast.LENGTH_LONG,
        ).show()
      } finally {
        qualitySwitching = false
      }
    }
  }
  val sleepTimerTimeRemaining by playerManager.playback.sleepTimerRemaining.collectAsState()
  val speedPresets by playerPreferences.speedPresets.collectAsState()
  val backgroundPlayback by playerPreferences.automaticBackgroundPlayback.collectAsState()
  val statisticsPage by playerManager.video.statisticsPage.collectAsState()
  val audioChannels by playerManager.audio.channels.collectAsState()
  val pitchCorrection by playerManager.audio.pitchCorrection.collectAsState()
  val customButtons by viewModel.customButtons.collectAsState()
  val mirror by playerManager.video.mirror.collectAsState()
  val flipVertical by playerManager.video.flipVertical.collectAsState()
  val ambientMode by playerManager.video.ambientMode.collectAsState()
  val abLoopA by playerManager.video.abLoopA.collectAsState()
  val abLoopB by playerManager.video.abLoopB.collectAsState()
  val abLoopActive = abLoopA != null
  val abLoopLabel = when {
    abLoopA == null -> "A-B Loop"
    abLoopB == null -> "Set B (${Utils.prettyTime(abLoopA!!.roundToInt())})"
    else -> "Clear A-B"
  }

  PlayerSheets(
    sheetShown = sheetShown,
    subtitles = subtitles,
    onAddSubtitle = playerManager.tracks::addSubtitle,
    onSelectSubtitle = playerManager.tracks::selectSubtitle,
    onSelectSecondarySubtitle = playerManager.tracks::selectSecondarySubtitle,
    wyzie = playerManager.wyzie,
    mediaTitle = mediaTitle,
    onOpenSheet = onOpenSheet,
    audioTracks = audioTracks,
    onAddAudio = playerManager.tracks::addAudio,
    onSelectAudio = { playerManager.tracks.toggleAudio(it.id) },
    qualityCurrentHeight = trackHeight ?: intentHeight ?: maxHeight(context),
    qualityHeights = availableHeights,
    videoTracks = videoTracks,
    qualityIsNetwork = isNetworkSource,
    qualitySwitching = qualitySwitching,
    onSelectQualityHeight = ::switchQuality,
    onSelectVideoTrack = { playerManager.tracks.selectVideo(it.id) },
    chapter = chapters.getOrNull(currentChapter),
    chapters = chapters,
    onSeekToChapter = playerManager.playback::seekToChapter,
    decoder = decoder,
    onUpdateDecoder = playerManager.video::setDecoder,
    speed = playbackSpeed,
    onSpeedChange = { playerManager.playback.setSpeed(it.toFixed(2)) },
    onMakeDefaultSpeed = { playerManager.playback.setDefaultSpeed(it.toFixed(2)) },
    onAddSpeedPreset = { playerPreferences.speedPresets += it.toFixed(2).toString() },
    onRemoveSpeedPreset = { playerPreferences.speedPresets -= it.toFixed(2).toString() },
    onResetSpeedPresets = playerPreferences.speedPresets::delete,
    speedPresets = speedPresets.map { it.toFloat() }.sorted(),
    onResetDefaultSpeed = playerManager.playback::resetSpeed,
    // More sheet state
    backgroundPlayback = backgroundPlayback,
    statisticsPage = statisticsPage,
    audioChannels = audioChannels,
    sleepTimerTimeRemaining = sleepTimerTimeRemaining,
    mirror = mirror,
    flipVertical = flipVertical,
    ambientMode = ambientMode,
    onStartSleepTimer = playerManager.playback::startSleepTimer,
    onBackgroundPlaybackChange = playerPreferences.automaticBackgroundPlayback::set,
    onStatisticsPageChange = playerManager.video::setStatisticsPage,
    onAudioChannelsChange = playerManager.audio::setChannels,
    onCustomButtonClick = playerManager::runCustomButton,
    onCustomButtonLongClick = { playerManager.runCustomButton(it, longPress = true) },
    onOpenFrameNav = viewModel::openFrameNav,
    onToggleMirror = playerManager.video::toggleMirror,
    onToggleFlipVertical = playerManager.video::toggleFlipVertical,
    onToggleAmbientMode = playerManager.video::toggleAmbientMode,
    onTakeScreenshot = {
      qualityScope.launch {
        playerManager.video.takeScreenshot(context, mediaTitle, includeSubtitles = true)
          .onSuccess { path ->
            android.widget.Toast.makeText(context, "Saved: $path", android.widget.Toast.LENGTH_SHORT).show()
          }
          .onFailure { err ->
            android.widget.Toast.makeText(
              context,
              "Screenshot failed: ${err.message ?: err.javaClass.simpleName}",
              android.widget.Toast.LENGTH_LONG,
            ).show()
          }
      }
    },
    buttons = customButtons.getButtons().toImmutableList(),
    onOpenPanel = onOpenPanel,
    onPitchCorrectionChange = playerManager.audio::setPitchCorrection,
    pitchCorrection = pitchCorrection,
    onDismissRequest = { onOpenSheet(Sheets.None) },
    abLoopActive = abLoopActive,
    abLoopLabel = abLoopLabel,
    onToggleAbLoop = playerManager.video::toggleAbLoop,
  )
}

@Composable
@Suppress("ViewModelForwarding")
private fun PlayerPanelsHost(viewModel: PlayerViewModel, onOpenPanel: (Panels) -> Unit) {
  val subtitles = viewModel.playerManager.subtitles
  val audio = viewModel.playerManager.audio
  val video = viewModel.playerManager.video
  val panel by viewModel.panelShown.collectAsState()
  var subtitleColorType by remember { mutableStateOf(SubColorType.Text) }
  val currentSubtitleColor by subtitles.colors.getValue(subtitleColorType).collectAsState()
  val debandSettings = video.debandSettings.mapValues { it.value.collectAsState().value }
  val filterValues = video.filters.mapValues { it.value.collectAsState().value }

  PlayerPanels(
    panelShown = panel,
    onDismissRequest = { onOpenPanel(Panels.None) },
    // Subtitle settings panel state
    isBold = subtitles.bold.collectAsState().value,
    isItalic = subtitles.italic.collectAsState().value,
    subJustify = subtitles.justification.collectAsState().value,
    subFont = subtitles.font.collectAsState().value,
    subFontSize = subtitles.fontSize.collectAsState().value,
    subBorderStyle = subtitles.borderStyle.collectAsState().value,
    subBorderSize = subtitles.borderSize.collectAsState().value,
    subShadowOffset = subtitles.shadowOffset.collectAsState().value,
    subColor = subtitleColorType,
    currentSubtitleColor = currentSubtitleColor,
    overrideAssSubs = subtitles.overrideAss.collectAsState().value,
    subScale = subtitles.scale.collectAsState().value,
    subPos = subtitles.position.collectAsState().value,
    onSubBoldChange = subtitles::setBold,
    onSubItalicChange = subtitles::setItalic,
    onSubJustifyChange = subtitles::setJustification,
    onSubFontChange = subtitles::setFont,
    onSubFontSizeChange = subtitles::setFontSize,
    onSubBorderStyleChange = subtitles::setBorderStyle,
    onSubBorderSizeChange = subtitles::setBorderSize,
    onSubShadowOffsetChange = subtitles::setShadowOffset,
    onSubColorChange = { subtitles.setColor(subtitleColorType, it) },
    onOverrideAssSubsChange = subtitles::setOverrideAss,
    onSubScaleChange = subtitles::setScale,
    onSubPosChange = subtitles::setPosition,
    onSubColorTypeChange = { subtitleColorType = it },
    onSubColorReset = { subtitles.resetColor(subtitleColorType) },
    onSubtitleSettingsReset = subtitles::resetTypography,
    onSubtitleMiscReset = subtitles::resetMisc,
    subDelayMsPrimary = subtitles.delayMs.collectAsState().value,
    subDelayMsSecondary = subtitles.secondaryDelayMs.collectAsState().value,
    subSpeed = subtitles.speed.collectAsState().value,
    onSubDelayPrimaryChange = subtitles::setDelay,
    onSubDelaySecondaryChange = subtitles::setSecondaryDelay,
    onSubSpeedChange = subtitles::setSpeed,
    onSubDelayApply = subtitles::saveDelaysAsDefault,
    onSubDelayReset = subtitles::resetTiming,
    audioDelayMs = audio.delayMs.collectAsState().value,
    onAudioDelayChange = audio::setDelay,
    onAudioDelayApply = audio::saveDelayAsDefault,
    onAudioDelayReset = audio::resetDelay,
    onDebandChange = video::setDebanding,
    onDebandReset = video::resetDebanding,
    onDebandSettingsChange = video::setDebandSetting,
    onVideoFilterChange = video::setFilter,
    onFilterReset = video::resetFilters,
    deband = video.debanding.collectAsState().value,
    isGpuNextEnabled = video.isGpuNext.collectAsState().value,
    filterValue = { filterValues[it] ?: 0 },
    debandSettings = { debandSettings[it] ?: 0 },
    modifier = Modifier,
  )
}

fun <T> playerControlsExitAnimationSpec(): FiniteAnimationSpec<T> = tween(
  durationMillis = 300,
  easing = FastOutSlowInEasing,
)

fun <T> playerControlsEnterAnimationSpec(): FiniteAnimationSpec<T> = tween(
  durationMillis = 100,
  easing = LinearOutSlowInEasing,
)

private fun formatTorrentSpeed(bytesPerSec: Long): String = when {
  bytesPerSec < 1024L -> "$bytesPerSec B/s"
  bytesPerSec < 1024L * 1024L -> String.format(java.util.Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
  else -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
}
