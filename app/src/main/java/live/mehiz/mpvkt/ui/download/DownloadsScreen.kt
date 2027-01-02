package live.mehiz.mpvkt.ui.download

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.download.DownloadStatus
import live.mehiz.mpvkt.download.MediaDownloader
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.ui.home.HomeScreen
import live.mehiz.mpvkt.ui.utils.LocalBackStack

@Serializable
object DownloadsScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    LaunchedEffect(Unit) { MediaDownloader.ensureLoaded(context) }
    val tasks by MediaDownloader.tasks.collectAsState()

    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Downloads") },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
        )
      },
    ) { padding ->
      if (tasks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
          Text("No downloads yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(tasks, key = { it.id }) { task ->
            Surface(
              shape = MaterialTheme.shapes.medium,
              color = MaterialTheme.colorScheme.surfaceContainerHigh,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = task.title.ifBlank { task.fileName },
                      style = MaterialTheme.typography.titleSmall,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when (task.status) {
                      DownloadStatus.Downloading -> "Downloading ${task.progress}% ${task.speedText}"
                      DownloadStatus.Paused -> "Paused at ${task.progress}%"
                      DownloadStatus.Completed -> "Completed"
                      DownloadStatus.Queued -> "Queued"
                      DownloadStatus.Failed -> task.error ?: "Failed"
                    }
                    Text(
                      text = subtitle,
                      style = MaterialTheme.typography.bodySmall,
                      color = if (task.status == DownloadStatus.Failed) {
                        MaterialTheme.colorScheme.error
                      } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                      },
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  when (task.status) {
                    DownloadStatus.Downloading -> IconButton(onClick = { MediaDownloader.pause(context, task.id) }) {
                      Icon(Icons.Default.Pause, contentDescription = "Pause")
                    }
                    DownloadStatus.Paused -> IconButton(onClick = { MediaDownloader.resume(context, task.id) }) {
                      Icon(Icons.Default.PlayArrow, contentDescription = "Resume")
                    }
                    DownloadStatus.Failed -> IconButton(onClick = { MediaDownloader.resume(context, task.id) }) {
                      Icon(Icons.Default.Refresh, contentDescription = "Retry")
                    }
                    DownloadStatus.Completed -> task.outputPath?.let { path ->
                      IconButton(onClick = { HomeScreen.playFile("file://$path", context) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                      }
                    }
                    else -> {}
                  }
                  IconButton(onClick = { MediaDownloader.remove(context, task.id) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove")
                  }
                }
                if (task.status == DownloadStatus.Downloading || task.status == DownloadStatus.Paused) {
                  LinearProgressIndicator(
                    progress = { task.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}
