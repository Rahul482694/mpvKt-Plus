package live.mehiz.mpvkt.ui.download

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.download.DownloadInfo
import live.mehiz.mpvkt.download.DownloadStatus
import live.mehiz.mpvkt.download.DownloadTask
import live.mehiz.mpvkt.download.MediaDownloader

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadCustomizeDialog(
  url: String,
  suggestedTitle: String? = null,
  onDismiss: () -> Unit,
  onStarted: () -> Unit = {},
) {
  val context = LocalContext.current
  var info by remember(url) { mutableStateOf<DownloadInfo?>(null) }
  var loading by remember(url) { mutableStateOf(true) }
  var error by remember(url) { mutableStateOf<String?>(null) }
  var retryKey by remember { mutableIntStateOf(0) }

  var audioOnly by remember { mutableStateOf(MediaDownloader.defaultAudioOnly(context)) }
  var selectedHeight by remember { mutableIntStateOf(MediaDownloader.defaultHeight(context)) }
  var selectedAudioExt by remember { mutableStateOf(MediaDownloader.defaultAudioExt(context)) }
  var selectedAudioId by remember { mutableStateOf<String?>(null) }
  var selectedSubs by remember { mutableStateOf<Set<String>>(emptySet()) }
  var fileName by remember(suggestedTitle) { mutableStateOf(MediaDownloader.sanitizeFileName(suggestedTitle ?: "video")) }
  var outputFolder by remember { mutableStateOf(MediaDownloader.defaultFolder(context, audioOnly)) }

  val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) {
      App.graph.fileManager.fromUri(uri)?.getFullPath()?.let { path ->
        outputFolder = path
      }
    }
  }

  LaunchedEffect(url, retryKey) {
    loading = true
    error = null
    try {
      val fetched = MediaDownloader.inspectFormats(context, url)
      info = fetched
      if (suggestedTitle.isNullOrBlank()) {
        fileName = MediaDownloader.sanitizeFileName(fetched.title)
      }
      if (fetched.videoFormats.isNotEmpty() && fetched.videoFormats.none { it.height == selectedHeight }) {
        selectedHeight = fetched.videoFormats.minByOrNull { kotlin.math.abs(it.height - selectedHeight) }?.height
          ?: fetched.videoFormats.first().height
      }
      selectedAudioId = fetched.audioFormats.firstOrNull()?.formatId
    } catch (t: Throwable) {
      error = t.message?.take(200) ?: "Failed to load formats."
    } finally {
      loading = false
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Download options", maxLines = 1, overflow = TextOverflow.Ellipsis) },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 420.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (loading) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp))
            Text("Fetching available qualities, audio & subtitles…")
          }
        } else if (error != null) {
          Text(error!!, color = MaterialTheme.colorScheme.error)
          OutlinedButton(onClick = { retryKey++ }) { Text("Retry") }
        } else {
          OutlinedTextField(
            value = fileName,
            onValueChange = { fileName = it },
            label = { Text("File name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text("Audio only", style = MaterialTheme.typography.titleSmall)
            Switch(checked = audioOnly, onCheckedChange = {
              audioOnly = it
              outputFolder = MediaDownloader.defaultFolder(context, it)
            })
          }
          if (audioOnly) {
            Text("Audio format", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf("mp3", "m4a", "opus").forEach { ext ->
                FilterChip(
                  selected = selectedAudioExt == ext,
                  onClick = { selectedAudioExt = ext },
                  label = { Text(ext.uppercase()) },
                )
              }
            }
          } else {
            val videos = info?.videoFormats.orEmpty()
            if (videos.isNotEmpty()) {
              Text("Video quality", style = MaterialTheme.typography.titleSmall)
              videos.forEach { vf ->
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedHeight = vf.height },
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  RadioButton(selected = selectedHeight == vf.height, onClick = { selectedHeight = vf.height })
                  Text(vf.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
              }
            }
          }
          val audios = info?.audioFormats.orEmpty()
          if (audios.isNotEmpty()) {
            HorizontalDivider()
            Text("Audio track / language", style = MaterialTheme.typography.titleSmall)
            audios.take(8).forEach { af ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable { selectedAudioId = af.formatId },
                verticalAlignment = Alignment.CenterVertically,
              ) {
                RadioButton(selected = selectedAudioId == af.formatId, onClick = { selectedAudioId = af.formatId })
                Text(af.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
          val subs = info?.subtitles.orEmpty()
          if (subs.isNotEmpty()) {
            HorizontalDivider()
            Text("Subtitles", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              subs.take(10).forEach { s ->
                val checked = s.langCode in selectedSubs
                FilterChip(
                  selected = checked,
                  onClick = {
                    selectedSubs = if (checked) selectedSubs - s.langCode else selectedSubs + s.langCode
                  },
                  label = { Text(s.label, maxLines = 1) },
                )
              }
            }
          }
          HorizontalDivider()
          OutlinedButton(
            onClick = { folderPicker.launch(null) },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
              "  ${outputFolder.substringAfterLast('/').ifBlank { "Folder" }}",
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    },
    confirmButton = {
      Button(
        enabled = !loading && error == null,
        onClick = {
          MediaDownloader.saveDefaults(context, selectedHeight, audioOnly, selectedAudioExt, outputFolder)
          val audioPart = selectedAudioId ?: "bestaudio"
          val selector = if (audioOnly) {
            audioPart
          } else {
            val vFmt = info?.videoFormats?.firstOrNull { it.height == selectedHeight }?.formatId
            if (vFmt != null) "$vFmt+$audioPart/best[height<=$selectedHeight]"
            else "bestvideo[height<=$selectedHeight]+$audioPart/best[height<=$selectedHeight]"
          }
          MediaDownloader.enqueue(
            context,
            DownloadTask(
              id = MediaDownloader.newTaskId(),
              url = url,
              title = info?.title ?: fileName,
              fileName = fileName,
              outputDir = outputFolder,
              formatSelector = selector,
              audioOnly = audioOnly,
              audioExt = selectedAudioExt,
              subtitleLangs = selectedSubs.toList(),
              status = DownloadStatus.Queued,
            ),
          )
          Toast.makeText(context, "Download started", Toast.LENGTH_SHORT).show()
          onStarted()
          onDismiss()
        },
      ) { Text("Download") }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
