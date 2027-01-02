package live.mehiz.mpvkt.ui.preferences

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.metadata.MediaDetailsClient
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.skip.SkipTimingsResolver
import live.mehiz.mpvkt.torrent.TorrentStreamEngine
import live.mehiz.mpvkt.ui.home.AppUpdateDialog
import live.mehiz.mpvkt.ui.home.samplePreviewRelease
import live.mehiz.mpvkt.ui.utils.LocalBackStack

@Serializable
object DeveloperOptionsScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    val scope = rememberCoroutineScope()
    val playerPrefs = App.graph.playerPreferences
    val advancedPrefs = App.graph.advancedPreferences
    val subsPrefs = App.graph.subtitlesPreferences

    val devEnabled by playerPrefs.developerOptionsEnabled.collectAsState()
    val liveStats by playerPrefs.liveStatsOverlay.collectAsState()

    var mpvConf by remember { mutableStateOf(advancedPrefs.mpvConf.get()) }
    var ytdlpCmd by remember { mutableStateOf("--version") }
    var ytdlpOutput by remember { mutableStateOf("") }
    var runningCmd by remember { mutableStateOf(false) }
    var showPreviewUpdate by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val streamCacheMb = remember(refreshTick) { dirSizeMb(File(context.cacheDir, "mpv-stream-cache")) }
    val torrentCacheMb = remember(refreshTick) { dirSizeMb(TorrentStreamEngine.cacheRoot(context)) }
    val detailsCacheMb = remember(refreshTick) { MediaDetailsClient.cacheSizeBytes(context) / (1024.0 * 1024.0) }
    val skipCacheMb = remember(refreshTick) { SkipTimingsResolver.cacheSizeBytes(context) / (1024.0 * 1024.0) }

    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Developer options") },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
        )
      },
    ) { padding ->
      Column(
        modifier = Modifier
          .fillMaxSize()
          .padding(padding)
          .verticalScroll(rememberScrollState())
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Enable Developer options", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text("Turn off to hide this menu from Settings.", style = MaterialTheme.typography.bodySmall)
          }
          Switch(
            checked = devEnabled,
            onCheckedChange = {
              playerPrefs.developerOptionsEnabled.set(it)
              if (!it) backstack.removeLastOrNull()
            },
          )
        }
        HorizontalDivider()
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Live stats overlay", style = MaterialTheme.typography.titleSmall)
            Text("Flicker-free HUD: FPS, bitrate, codec, dropped frames, cache.", style = MaterialTheme.typography.bodySmall)
          }
          Switch(checked = liveStats, onCheckedChange = { playerPrefs.liveStatsOverlay.set(it) })
        }
        HorizontalDivider()
        Text("Raw mpv.conf editor", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
          value = mpvConf,
          onValueChange = { mpvConf = it },
          modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 180.dp),
          textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
        Button(onClick = {
          advancedPrefs.mpvConf.set(mpvConf)
          Toast.makeText(context, "Saved mpv.conf (applies on next video)", Toast.LENGTH_SHORT).show()
        }) { Text("Save mpv.conf") }

        HorizontalDivider()
        Text("yt-dlp command runner", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
          value = ytdlpCmd,
          onValueChange = { ytdlpCmd = it },
          label = { Text("Arguments") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            enabled = !runningCmd,
            onClick = {
              runningCmd = true
              ytdlpOutput = "Running…"
              scope.launch {
                ytdlpOutput = withContext(Dispatchers.IO) {
                  runCatching {
                    YoutubeDL.getInstance().init(context.applicationContext)
                    val args = ytdlpCmd.trim().split(Regex("\\s+")).filter(String::isNotBlank)
                    val req = YoutubeDLRequest(emptyList())
                    args.forEach { req.addOption(it) }
                    val res = YoutubeDL.getInstance().execute(req, "dev-${System.nanoTime()}")
                    (res.out.orEmpty() + "\n" + res.err.orEmpty()).trim().take(2500)
                  }.getOrElse { it.message ?: "Error" }
                }
                runningCmd = false
              }
            },
          ) { Text(if (runningCmd) "Running…" else "Run") }
          OutlinedButton(onClick = {
            val logs = runCatching {
              Runtime.getRuntime().exec("logcat -d -t 120").inputStream.bufferedReader().readText()
            }.getOrDefault("Unavailable")
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("MPV UI logs", logs))
            Toast.makeText(context, "Recent logs copied to clipboard", Toast.LENGTH_SHORT).show()
          }) { Text("Copy logs") }
        }
        if (ytdlpOutput.isNotBlank()) {
          Text(
            ytdlpOutput,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
          )
        }

        HorizontalDivider()
        Text("Caches", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
          String.format(
            Locale.US,
            "Stream: %.1f MB · Torrent: %.1f MB · Details: %.1f MB · Skip: %.2f MB",
            streamCacheMb, torrentCacheMb, detailsCacheMb, skipCacheMb,
          ),
          style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = {
            File(context.cacheDir, "mpv-stream-cache").deleteRecursively()
            TorrentStreamEngine.clearCache(context)
            refreshTick++
            Toast.makeText(context, "Stream & torrent caches cleared", Toast.LENGTH_SHORT).show()
          }) { Text("Clear stream") }
          OutlinedButton(onClick = {
            MediaDetailsClient.clearCache(context)
            SkipTimingsResolver.clearCache(context)
            refreshTick++
            Toast.makeText(context, "Metadata & skip caches cleared", Toast.LENGTH_SHORT).show()
          }) { Text("Clear meta") }
        }

        HorizontalDivider()
        Text("Tools", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = {
            val k = subsPrefs.wyzieKey.get().trim()
            Toast.makeText(
              context,
              if (k.isBlank()) "No Wyzie key saved" else "Wyzie key present (${k.take(8)}…)",
              Toast.LENGTH_SHORT,
            ).show()
          }) { Text("Test Wyzie key") }
          OutlinedButton(onClick = { showPreviewUpdate = true }) { Text("Preview update") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { confirmReset = "history" }) { Text("Clear history") }
          OutlinedButton(onClick = { confirmReset = "settings" }) { Text("Reset settings") }
        }
      }
    }

    if (showPreviewUpdate) {
      AppUpdateDialog(samplePreviewRelease()) { showPreviewUpdate = false }
    }
    confirmReset?.let { what ->
      AlertDialog(
        onDismissRequest = { confirmReset = null },
        title = { Text("Confirm reset") },
        text = {
          Text(
            if (what == "history") "Clear all saved playback positions, speeds, and track memory?"
            else "Reset stream, network, and playback history preferences to defaults?",
          )
        },
        confirmButton = {
          TextButton(onClick = {
            scope.launch {
              if (what == "history") {
                withContext(Dispatchers.IO) { App.graph.playbackStateRepository.clearAllPlaybackStates() }
                context.getSharedPreferences("network_history", Context.MODE_PRIVATE).edit().clear().apply()
                Toast.makeText(context, "Playback memory cleared", Toast.LENGTH_SHORT).show()
              } else {
                context.getSharedPreferences("home", Context.MODE_PRIVATE).edit().clear().apply()
                Toast.makeText(context, "Home preferences reset", Toast.LENGTH_SHORT).show()
              }
              confirmReset = null
            }
          }) { Text("Confirm") }
        },
        dismissButton = {
          TextButton(onClick = { confirmReset = null }) { Text("Cancel") }
        },
      )
    }
  }

  private fun dirSizeMb(dir: File): Double = runCatching {
    if (!dir.exists()) 0.0 else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024.0 * 1024.0)
  }.getOrDefault(0.0)
}
