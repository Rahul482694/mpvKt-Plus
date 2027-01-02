package live.mehiz.mpvkt.ui.player.controls.components.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.presentation.components.PlayerSheet
import live.mehiz.mpvkt.queue.PlaybackQueue
import live.mehiz.mpvkt.queue.QueueItem
import live.mehiz.mpvkt.ui.home.MediaLibraryItem
import live.mehiz.mpvkt.ui.home.queryMediaLibrary

/**
 * Opened by tapping the playing video title in the player.
 * Shows all videos on storage with search; tapping adds/removes with 1, 2, 3 number badges
 * in exact click order, and current queue supports reorder and clear-all.
 */
@Composable
fun QueuePickerSheet(
  currentUriString: String?,
  onPlayItem: (QueueItem) -> Unit,
  onDismissRequest: () -> Unit,
) {
  val context = LocalContext.current
  LaunchedEffect(Unit) { PlaybackQueue.ensureLoaded(context) }
  val queue by PlaybackQueue.items.collectAsState()
  var query by remember { mutableStateOf("") }
  var library by remember { mutableStateOf<List<MediaLibraryItem>>(emptyList()) }

  LaunchedEffect(Unit) {
    library = withContext(Dispatchers.IO) { runCatching { queryMediaLibrary(context) }.getOrDefault(emptyList()) }
  }

  val filtered = remember(library, query) {
    val q = query.trim()
    if (q.isEmpty()) library else library.filter { it.name.contains(q, ignoreCase = true) }
  }

  PlayerSheet(onDismissRequest = onDismissRequest) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 500.dp)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Playlist queue (${queue.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (queue.isNotEmpty()) {
          TextButton(onClick = { PlaybackQueue.clear(context) }) {
            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(" Clear")
          }
        }
      }
      if (queue.isNotEmpty()) {
        LazyColumn(modifier = Modifier.heightIn(max = 150.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          itemsIndexed(queue, key = { idx, it -> "${it.uriString}:$idx" }) { idx, item ->
            val playing = item.uriString == currentUriString
            Surface(
              color = if (playing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
              shape = MaterialTheme.shapes.small,
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable { onPlayItem(item) }
                  .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Box(
                  modifier = Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                  contentAlignment = Alignment.Center,
                ) {
                  Text("${idx + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary)
                }
                Text(
                  text = if (playing) "Playing · ${item.title}" else item.title,
                  modifier = Modifier.weight(1f),
                  style = MaterialTheme.typography.bodySmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = { PlaybackQueue.move(context, idx, idx - 1) }, enabled = idx > 0, modifier = Modifier.size(28.dp)) {
                  Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { PlaybackQueue.move(context, idx, idx + 1) }, enabled = idx < queue.lastIndex, modifier = Modifier.size(28.dp)) {
                  Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { PlaybackQueue.removeAt(context, idx) }, modifier = Modifier.size(28.dp)) {
                  Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                }
              }
            }
          }
        }
        HorizontalDivider()
      }
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("Search videos to queue…") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(filtered, key = { it.uri.toString() }) { media ->
          val badge = queue.indexOfFirst { it.uriString == media.uri.toString() }.takeIf { it >= 0 }?.plus(1)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable {
                PlaybackQueue.toggle(
                  context,
                  QueueItem(media.uri.toString(), media.name, media.duration ?: 0L),
                )
              }
              .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (badge != null) {
              Box(
                modifier = Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
              ) {
                Text("$badge", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary)
              }
            } else {
              Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
              Text(media.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
              val dur = media.duration?.takeIf { it > 0 }?.let { formatDur(it) } ?: ""
              if (dur.isNotEmpty()) {
                Text(dur, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      }
    }
  }
}

private fun formatDur(ms: Long): String {
  val total = ms / 1000L
  val h = total / 3600
  val m = (total % 3600) / 60
  val s = total % 60
  return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
  else String.format(java.util.Locale.US, "%d:%02d", m, s)
}
