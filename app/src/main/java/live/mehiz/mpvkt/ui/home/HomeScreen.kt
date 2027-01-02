package live.mehiz.mpvkt.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.github.k1rakishou.fsaf.FileManager
import `is`.xyz.mpv.Utils.PROTOCOLS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.privatefolder.PrivateVault
import live.mehiz.mpvkt.torrent.PreparedTorrent
import live.mehiz.mpvkt.torrent.TorrentStreamEngine
import live.mehiz.mpvkt.torrent.TorrentVideoFile
import live.mehiz.mpvkt.ui.download.DownloadCustomizeDialog
import live.mehiz.mpvkt.ui.player.PlayerActivity
import live.mehiz.mpvkt.ui.preferences.PreferencesScreen
import live.mehiz.mpvkt.ui.privatefolder.PrivateFolderScreen
import live.mehiz.mpvkt.ui.privatefolder.PrivatePinDialog
import live.mehiz.mpvkt.ui.utils.LocalBackStack

private enum class OpenLinkMode { Direct, YtDlp, Torrent }

@Serializable
object HomeScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    val scope = rememberCoroutineScope()
    var showUrlDialog by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var resolveStatus by remember { mutableStateOf("") }
    var resolveElapsed by remember { mutableStateOf(0) }
    val resolver = remember { YtDlpResolver() }
    var resolveJob by remember { mutableStateOf<Job?>(null) }
    var resolveError by remember { mutableStateOf<String?>(null) }
    var errorDetails by remember { mutableStateOf<String?>(null) }
    var savedLinks by remember { mutableStateOf<List<SavedLink>>(emptyList()) }
    var appUpdate by remember { mutableStateOf<AppRelease?>(null) }
    var selectionBar by remember { mutableStateOf<MediaSelectionBarState?>(null) }
    var showSelectionMenu by remember { mutableStateOf(false) }
    var showPrivatePin by remember { mutableStateOf(false) }
    var downloadTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(Unit) { appUpdate = checkForAppUpdate(context); prewarmYtDlp(context) }

    var pendingTorrent by remember { mutableStateOf<PreparedTorrent?>(null) }

    fun launchTorrentFile(prepared: PreparedTorrent, file: TorrentVideoFile) {
      if (resolving) return
      resolving = true
      resolveError = null
      errorDetails = null
      resolveStatus = "Starting torrent stream…"
      resolveElapsed = 0
      resolveJob = scope.launch {
        try {
          val session = TorrentStreamEngine.startStream(context, prepared, file.index)
          pendingTorrent = null
          showUrlDialog = false
          val intent = Intent(Intent.ACTION_VIEW, session.streamUrl.toUri()).apply {
            setClass(context, PlayerActivity::class.java)
            putExtra(HomeScreen.EXTRA_IS_TORRENT, true)
            putExtra("title", session.title)
          }
          context.startActivity(intent)
        } catch (ce: CancellationException) {
          throw ce
        } catch (t: Throwable) {
          errorDetails = t.stackTraceToString().take(2000)
          resolveError = t.message?.takeIf { it.isNotBlank() } ?: "Could not start torrent stream."
        } finally {
          resolving = false
          resolveJob = null
        }
      }
    }

    fun openTorrentMagnet(rawUrl: String) {
      val magnet = TorrentStreamEngine.firstMagnetLink(rawUrl) ?: rawUrl.trim()
      if (!TorrentStreamEngine.isMagnetLink(magnet) || resolving) return
      resolving = true
      resolveError = null
      errorDetails = null
      resolveStatus = "Connecting to peers…"
      resolveElapsed = 0
      resolveJob = scope.launch {
        val ticker = launch {
          while (true) {
            delay(1000)
            resolveElapsed += 1
          }
        }
        try {
          val appCtx = context.applicationContext
          launch(Dispatchers.IO) {
            NetworkHistory.recordOpened(appCtx, magnet, null, ytdlp = false)
          }
          val prepared = TorrentStreamEngine.prepareMagnet(context, magnet) { resolveStatus = it }
          launch(Dispatchers.IO) {
            NetworkHistory.recordOpened(appCtx, magnet, prepared.name, ytdlp = false)
          }
          if (prepared.videoFiles.size == 1) {
            val file = prepared.videoFiles.first()
            val session = TorrentStreamEngine.startStream(context, prepared, file.index)
            showUrlDialog = false
            val intent = Intent(Intent.ACTION_VIEW, session.streamUrl.toUri()).apply {
              setClass(context, PlayerActivity::class.java)
              putExtra(HomeScreen.EXTRA_IS_TORRENT, true)
              putExtra("title", session.title)
            }
            context.startActivity(intent)
          } else {
            pendingTorrent = prepared
          }
        } catch (ce: CancellationException) {
          TorrentStreamEngine.stopStream(deleteFiles = true)
          resolveError = null
        } catch (t: Throwable) {
          errorDetails = t.stackTraceToString().take(2000)
          resolveError = t.message?.takeIf { it.isNotBlank() } ?: "Failed to open magnet link."
        } finally {
          ticker.cancel()
          resolving = false
          resolveJob = null
          savedLinks = NetworkHistory.list(context)
        }
      }
    }

    val torrentFilePicker = rememberLauncherForActivityResult(
      ActivityResultContracts.OpenDocument(),
    ) { uri ->
      if (uri == null || resolving) return@rememberLauncherForActivityResult
      resolving = true
      resolveError = null
      errorDetails = null
      resolveStatus = "Reading .torrent file…"
      resolveElapsed = 0
      resolveJob = scope.launch {
        try {
          val bytes = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
              ?: throw IllegalStateException("Could not open the selected .torrent file.")
          }
          val prepared = TorrentStreamEngine.prepareTorrentBytes(bytes)
          if (prepared.videoFiles.size == 1) {
            val file = prepared.videoFiles.first()
            val session = TorrentStreamEngine.startStream(context, prepared, file.index)
            showUrlDialog = false
            val intent = Intent(Intent.ACTION_VIEW, session.streamUrl.toUri()).apply {
              setClass(context, PlayerActivity::class.java)
              putExtra(HomeScreen.EXTRA_IS_TORRENT, true)
              putExtra("title", session.title)
            }
            context.startActivity(intent)
          } else {
            pendingTorrent = prepared
          }
        } catch (ce: CancellationException) {
          TorrentStreamEngine.stopStream(deleteFiles = true)
          resolveError = null
        } catch (t: Throwable) {
          errorDetails = t.stackTraceToString().take(2000)
          resolveError = t.message?.takeIf { it.isNotBlank() } ?: "Failed to read .torrent file."
        } finally {
          resolving = false
          resolveJob = null
        }
      }
    }

    // Open a network link: direct links launch immediately with zero blocking
    // I/O; yt-dlp page links resolve first; magnet links stream via peers.
    fun openNetworkLink(rawUrl: String, mode: OpenLinkMode) {
      val url = firstLink(rawUrl) ?: rawUrl.trim()
      if (url.isEmpty() || resolving) return
      if (mode == OpenLinkMode.Torrent || TorrentStreamEngine.isMagnetLink(url)) {
        openTorrentMagnet(url)
        return
      }
      if (mode == OpenLinkMode.Direct) {
        val resumeSeconds = savedLinks.firstOrNull { it.url == url }?.positionSeconds ?: 0
        showUrlDialog = false
        resolveError = null
        errorDetails = null
        context.startActivity(
          playerIntent(context, url, ResolvedStream(url, null, emptyMap()), resumeSeconds),
        )
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) {
          NetworkHistory.recordOpened(appCtx, url, null, ytdlp = false)
        }
        return
      }
      resolving = true
      resolveError = null
      errorDetails = null
      resolveStatus = context.getString(R.string.home_resolving_ytdlp)
      resolveElapsed = 0
      resolveJob = scope.launch {
        val ticker = launch {
          while (true) {
            delay(1000)
            resolveElapsed += 1
          }
        }
        try {
          val resumeSeconds = NetworkHistory.get(context, url)?.positionSeconds ?: 0
          NetworkHistory.recordOpened(context, url, null, ytdlp = true)
          val resolved = resolver.resolve(context, url) { resolveStatus = it }
          NetworkHistory.recordOpened(context, url, resolved.title, ytdlp = true)
          showUrlDialog = false
          context.startActivity(playerIntent(context, url, resolved, resumeSeconds))
        } catch (e: CancellationException) {
          // User cancelled: process already destroyed, dialog stays open.
          resolveError = null
        } catch (e: Throwable) { // yt-dlp init can throw Error (e.g. ExceptionInInitializerError), not just Exception
          errorDetails = (e as? ResolveException)?.details ?: e.stackTraceToString().take(2000)
          resolveError = e.message?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.home_resolve_failed)
        } finally {
          ticker.cancel()
          resolving = false
          resolveJob = null
          savedLinks = NetworkHistory.list(context)
        }
      }
    }

    val fileManager = remember { App.graph.fileManager }
    val documentPicker = rememberLauncherForActivityResult(
      ActivityResultContracts.OpenDocument(),
    ) {
      if (it == null) return@rememberLauncherForActivityResult
      runCatching {
        context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      playFile(it.toString(), context)
    }
    val directoryPicker = rememberLauncherForActivityResult(
      ActivityResultContracts.OpenDocumentTree(),
    ) {
      if (it == null) return@rememberLauncherForActivityResult
      runCatching {
        context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val picked = fileManager.fromUri(it) ?: return@rememberLauncherForActivityResult
      backstack.add(FilePickerScreen(picked.getFullPath()))
    }

    Scaffold(
      topBar = {
        val bar = selectionBar
        if (bar != null) {
          TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            navigationIcon = {
              IconButton(onClick = { showSelectionMenu = false; bar.onCancel() }) {
                Icon(Icons.Default.Close, contentDescription = "Cancel selection")
              }
            },
            title = {
              Text(
                text = "${bar.count} selected",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            },
            actions = {
              IconButton(onClick = bar.onToggleSelectAll) {
                Icon(
                  Icons.Default.SelectAll,
                  contentDescription = if (bar.allSelected) "Deselect all" else "Select all",
                )
              }
              IconButton(onClick = bar.onShare) {
                Icon(Icons.Default.Share, contentDescription = "Share selected")
              }
              IconButton(onClick = bar.onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete selected")
              }
              IconButton(onClick = { showSelectionMenu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "More options")
              }
              DropdownMenu(
                expanded = showSelectionMenu,
                onDismissRequest = { showSelectionMenu = false },
              ) {
                if (bar.count == 1) {
                  DropdownMenuItem(
                    text = { Text("Play") },
                    onClick = { showSelectionMenu = false; bar.onPlay() },
                  )
                  bar.onPlayFromStart?.let { onPlayFromStart ->
                    DropdownMenuItem(
                      text = { Text("Play from start") },
                      onClick = { showSelectionMenu = false; onPlayFromStart() },
                    )
                  }
                  DropdownMenuItem(
                    text = { Text(if (bar.isSingleWatched) "Mark as unwatched" else "Mark as watched") },
                    onClick = {
                      showSelectionMenu = false
                      if (bar.isSingleWatched) bar.onMarkUnwatched() else bar.onMarkWatched()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("File info") },
                    onClick = { showSelectionMenu = false; bar.onFileInfo() },
                  )
                  if (bar.canRename) {
                    DropdownMenuItem(
                      text = { Text("Rename") },
                      onClick = { showSelectionMenu = false; bar.onRename() },
                    )
                  }
                  bar.onMoveToPrivate?.let { onMoveToPrivate ->
                    DropdownMenuItem(
                      text = { Text("Move to private") },
                      onClick = { showSelectionMenu = false; onMoveToPrivate() },
                    )
                  }
                } else {
                  DropdownMenuItem(
                    text = { Text("Mark as watched") },
                    onClick = { showSelectionMenu = false; bar.onMarkWatched() },
                  )
                  DropdownMenuItem(
                    text = { Text("Mark as unwatched") },
                    onClick = { showSelectionMenu = false; bar.onMarkUnwatched() },
                  )
                }
                bar.onAllowAllFiles?.let { onAllowAll ->
                  DropdownMenuItem(
                    text = { Text("Allow all-files access (optional)") },
                    onClick = { showSelectionMenu = false; onAllowAll() },
                  )
                }
              }
            },
          )
        } else {
          TopAppBar(
            title = {
              Text(
                text = stringResource(id = R.string.app_name),
                modifier = Modifier.combinedClickable(
                  interactionSource = remember { MutableInteractionSource() },
                  indication = null,
                  onClick = {},
                  onLongClick = { showPrivatePin = true },
                ),
              )
            },
            actions = {
              IconButton(onClick = { documentPicker.launch(arrayOf("*/*")) }) {
                Icon(
                  Icons.Default.FileOpen,
                  contentDescription = stringResource(R.string.home_pick_file),
                )
              }
              IconButton(onClick = { directoryPicker.launch(null) }) {
                Icon(
                  Icons.Default.FolderOpen,
                  contentDescription = stringResource(R.string.home_open_file_picker),
                )
              }
              IconButton(onClick = { backstack.add(PreferencesScreen) }) {
                Icon(Icons.Default.Settings, contentDescription = null)
              }
            },
            navigationIcon = {
              Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground),
                contentDescription = "app_logo",
              )
            },
          )
        }
      },
      floatingActionButton = {
        if (selectionBar == null) {
          // Direct internet stream entry, tucked in the bottom corner.
          FloatingActionButton(
            onClick = {
              savedLinks = NetworkHistory.list(context)
              resolveError = null
              showUrlDialog = true
            },
          ) {
            Icon(
              Icons.Default.Link,
              contentDescription = stringResource(R.string.home_open_url),
            )
          }
        }
      },
    ) { padding ->
      // All video files, flat, directly on the home screen.
      MediaLibrary(
        modifier = Modifier.padding(padding),
        onSelectionBarChange = { selectionBar = it },
      )
    }

    appUpdate?.let { release ->
      AppUpdateDialog(release) { appUpdate = null }
    }
    if (showUrlDialog) {
      // If a link was copied, pre-fill it so he just taps Open.
      val clipboardText = remember {
        runCatching {
          val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          clipboardLink(clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString())
        }.getOrNull()
      }
      val uri = rememberTextFieldState(initialText = clipboardText ?: "")
      // An empty box is neutral: only flag a protocol problem once something is typed.
      val urlText = uri.text.toString()
      val candidateUrl = firstLink(urlText) ?: urlText.trim()
      val isUrlValid = urlText.isBlank() || isURLValid(candidateUrl)
      // picked automatically until the user taps one explicitly
      var chosenMode by remember { mutableStateOf<OpenLinkMode?>(null) }
      val detectedMode = when {
        TorrentStreamEngine.isMagnetLink(candidateUrl) -> OpenLinkMode.Torrent
        needsYtDlp(candidateUrl) -> OpenLinkMode.YtDlp
        else -> OpenLinkMode.Direct
      }
      val activeMode = chosenMode ?: detectedMode
      // Prefetch and cache yt-dlp / YouTube links in the background so tapping Open starts immediately.
      LaunchedEffect(candidateUrl, activeMode, resolving) {
        if (!resolving && activeMode == OpenLinkMode.YtDlp && candidateUrl.isNotBlank() && isURLValid(candidateUrl) &&
          (candidateUrl.startsWith("http://", ignoreCase = true) ||
            candidateUrl.startsWith("https://", ignoreCase = true))
        ) {
          delay(350)
          prefetchStream(context, candidateUrl)
        }
      }
      AlertDialog(
        onDismissRequest = {
          if (resolving) {
            resolver.cancel()
            TorrentStreamEngine.stopStream(deleteFiles = true)
            resolveJob?.cancel()
          } else {
            showUrlDialog = false
          }
        },
        title = { Text(stringResource(R.string.home_open_url)) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              state = uri,
              modifier = Modifier.fillMaxWidth(),
              label = { Text("Video URL or magnet link") },
              supportingText = {
                Text(
                  when {
                    resolveError != null -> resolveError!!
                    !isUrlValid -> stringResource(R.string.home_invalid_protocol)
                    else -> ""
                  },
                )
              },
              trailingIcon = {
                if (!isUrlValid) Icon(Icons.Filled.Info, null)
              },
              isError = !isUrlValid || resolveError != null,
              lineLimits = TextFieldLineLimits.SingleLine,
              enabled = !resolving,
            )
            val modeOptions = listOf(
              OpenLinkMode.Direct to "Direct",
              OpenLinkMode.YtDlp to "yt-dlp",
              OpenLinkMode.Torrent to "Torrent",
            )
            Surface(
              modifier = Modifier.fillMaxWidth(),
              shape = RoundedCornerShape(50),
              color = MaterialTheme.colorScheme.surfaceContainerHighest,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                modeOptions.forEach { (value, label) ->
                  val selected = activeMode == value
                  Surface(
                    modifier = Modifier
                      .weight(1f)
                      .clip(RoundedCornerShape(50))
                      .clickable(enabled = !resolving) { chosenMode = value },
                    shape = RoundedCornerShape(50),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                  ) {
                    Text(
                      text = label,
                      style = MaterialTheme.typography.labelLarge,
                      color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                      } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                      },
                      maxLines = 1,
                      modifier = Modifier.padding(vertical = 8.dp),
                      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                  }
                }
              }
            }
            if (activeMode == OpenLinkMode.Torrent) {
              OutlinedButton(
                onClick = {
                  torrentFilePicker.launch(
                    arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"),
                  )
                },
                enabled = !resolving,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Pick .torrent file", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
            val details = errorDetails
            if (details != null && resolveError != null) {
              TextButton(
                onClick = {
                  val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                  clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("MPV UI error", details))
                },
              ) { Text("Copy full error") }
            }
            if (resolving && resolveStatus.isNotEmpty()) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Text("$resolveStatus ${resolveElapsed}s")
              }
            }
            if (savedLinks.isNotEmpty()) {
              Text(
                text = stringResource(R.string.home_recent_links),
                style = MaterialTheme.typography.titleSmall,
              )
              LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                items(savedLinks, key = { it.url }) { link ->
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clickable(enabled = !resolving) {
                        val mode = when {
                          TorrentStreamEngine.isMagnetLink(link.url) -> OpenLinkMode.Torrent
                          link.ytdlp -> OpenLinkMode.YtDlp
                          else -> OpenLinkMode.Direct
                        }
                        openNetworkLink(link.url, mode)
                      }
                      .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = link.title ?: link.url,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      val detail = when {
                        link.positionSeconds > 0 -> stringResource(
                          R.string.home_resume_at,
                          formatClock(link.positionSeconds),
                        )
                        link.watched -> stringResource(R.string.home_media_watched)
                        else -> link.url
                      }
                      Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                    if (link.watched && link.positionSeconds == 0) {
                      Icon(
                        Icons.Filled.Check,
                        contentDescription = stringResource(R.string.home_media_watched),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                      )
                    }
                    if (!TorrentStreamEngine.isMagnetLink(link.url) &&
                      (link.url.startsWith("http://", ignoreCase = true) ||
                        link.url.startsWith("https://", ignoreCase = true))
                    ) {
                      IconButton(
                        enabled = !resolving,
                        onClick = { downloadTarget = link.url to link.title },
                      ) {
                        Icon(
                          Icons.Filled.Download,
                          contentDescription = "Download",
                          modifier = Modifier.size(18.dp),
                        )
                      }
                    }
                    IconButton(
                      onClick = {
                        NetworkHistory.remove(context, link.url)
                        savedLinks = NetworkHistory.list(context)
                      },
                    ) {
                      Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.home_delete_link),
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  }
                }
              }
            }
          }
        },
        confirmButton = {
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (activeMode != OpenLinkMode.Torrent &&
              (candidateUrl.startsWith("http://", ignoreCase = true) ||
                candidateUrl.startsWith("https://", ignoreCase = true))
            ) {
              TextButton(
                onClick = { downloadTarget = candidateUrl to null },
                enabled = isUrlValid && !resolving,
              ) {
                Text("Download")
              }
            }
            TextButton(
              onClick = { openNetworkLink(uri.text.toString(), activeMode) },
              enabled = uri.text.isNotBlank() && isUrlValid && !resolving,
            ) {
              Text(stringResource(R.string.home_open_url))
            }
          }
        },
        dismissButton = {
          TextButton(onClick = {
            if (resolving) {
              resolver.cancel()
              TorrentStreamEngine.stopStream(deleteFiles = true)
              resolveJob?.cancel()
            } else {
              showUrlDialog = false
            }
          }) {
            Text(stringResource(R.string.generic_cancel))
          }
        },
      )
    }

    pendingTorrent?.let { prepared ->
      AlertDialog(
        onDismissRequest = {
          pendingTorrent = null
          TorrentStreamEngine.stopStream(deleteFiles = true)
        },
        title = {
          Text(
            text = prepared.name,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        },
        text = {
          LazyColumn(
            modifier = Modifier.heightIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            items(prepared.videoFiles, key = { it.index }) { file ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable(enabled = !resolving) { launchTorrentFile(prepared, file) }
                  .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                Icon(
                  Icons.Filled.Movie,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    text = formatSize(file.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        },
        confirmButton = {},
        dismissButton = {
          TextButton(onClick = {
            pendingTorrent = null
            TorrentStreamEngine.stopStream(deleteFiles = true)
          }) {
            Text(stringResource(R.string.generic_cancel))
          }
        },
      )
    }
    if (showPrivatePin) {
      val pinSet = remember(showPrivatePin) { PrivateVault.isPinSet(context) }
      PrivatePinDialog(
        title = if (pinSet) "Private Folder" else "Set Private PIN",
        subtitle = if (pinSet) "Enter 4-digit PIN" else "Choose a 4-digit PIN to create your hidden folder",
        onPinEntered = { entered ->
          if (!pinSet) {
            PrivateVault.setPin(context, entered)
            showPrivatePin = false
            backstack.add(PrivateFolderScreen)
            true
          } else if (PrivateVault.verifyPin(context, entered)) {
            showPrivatePin = false
            backstack.add(PrivateFolderScreen)
            true
          } else {
            // Wrong PIN returns straight to home revealing nothing.
            showPrivatePin = false
            true
          }
        },
        onDismiss = { showPrivatePin = false },
      )
    }
    downloadTarget?.let { (url, suggestedTitle) ->
      DownloadCustomizeDialog(
        url = url,
        suggestedTitle = suggestedTitle,
        onDismiss = { downloadTarget = null },
      )
    }
  }

  private fun formatSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
  }

  private fun formatClock(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
      String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
      String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
    }
  }

  // Basically a copy of:
  // https://github.com/mpv-android/mpv-android/blob/32cbff3cedea73b4616b34542cb95bf1d00504cc/app/src/main/java/is/xyz/mpv/Utils.kt#L406
  private fun isURLValid(url: String): Boolean {
    if (TorrentStreamEngine.isMagnetLink(url)) return true
    val uri = url.toUri()
    return uri.isHierarchical && !uri.isRelative &&
      !(uri.host.isNullOrBlank() && uri.path.isNullOrBlank()) &&
      PROTOCOLS.contains(uri.scheme?.lowercase())
  }

  fun playFile(filepath: String, context: Context) {
    val i = Intent(Intent.ACTION_VIEW, filepath.toUri())
    i.setClass(context, PlayerActivity::class.java)
    context.startActivity(i)
  }

  const val EXTRA_ORIGINAL_URL = "mpvkt_original_url"
  const val EXTRA_IS_TORRENT = "mpvkt_is_torrent"
  const val EXTRA_IS_PRIVATE = "mpvkt_is_private"
  const val EXTRA_AUDIO_URL = "mpvkt_audio_url"
  const val EXTRA_AUDIO_URLS = "mpvkt_audio_urls"
  const val EXTRA_AUDIO_TITLES = "mpvkt_audio_titles"
  const val EXTRA_AUDIO_LANGS = "mpvkt_audio_langs"
  const val EXTRA_PREFERRED_AUDIO_LANG = "mpvkt_preferred_audio_lang"
  const val EXTRA_PREFERRED_AUDIO_TITLE = "mpvkt_preferred_audio_title"
  const val EXTRA_CAPTION_URLS = "mpvkt_caption_urls"
  const val EXTRA_CAPTION_TITLES = "mpvkt_caption_titles"
  const val EXTRA_CAPTION_LANGS = "mpvkt_caption_langs"
  const val EXTRA_QUALITY_HEIGHT = "mpvkt_quality_height"
  const val EXTRA_AVAILABLE_HEIGHTS = "mpvkt_available_heights"
  const val EXTRA_START_PAUSED = "mpvkt_start_paused"
}
