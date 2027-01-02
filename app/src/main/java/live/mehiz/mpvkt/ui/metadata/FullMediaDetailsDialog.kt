package live.mehiz.mpvkt.ui.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.metadata.FullMediaDetails
import live.mehiz.mpvkt.metadata.MediaDetailsClient
import live.mehiz.mpvkt.subs.TitleHit

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FullMediaDetailsDialog(
  fileName: String,
  fileDetailsText: String,
  initialDetails: FullMediaDetails?,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val json = remember { Json { ignoreUnknownKeys = true } }
  var details by remember(fileName) { mutableStateOf(initialDetails ?: MediaDetailsClient.readCached(context, fileName)) }
  var loading by remember(fileName) { mutableStateOf(details == null) }
  var pickMatches by remember { mutableStateOf<List<TitleHit>?>(null) }
  var reloadTick by remember { mutableStateOf(0) }

  LaunchedEffect(fileName, reloadTick) {
    if (details == null || reloadTick > 0) {
      loading = true
      details = MediaDetailsClient.fetchDetails(context, fileName, json)
      loading = false
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = null,
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 480.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (loading) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(vertical = 24.dp),
          ) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
            Text("Fetching movie/show details…")
          }
        } else if (details == null) {
          Text("No details found", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          Text(
            "Check your internet connection or pick a match manually.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          val d = details!!
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteImage(
              url = d.posterUrl,
              modifier = Modifier
                .width(96.dp)
                .height(144.dp)
                .clip(RoundedCornerShape(8.dp)),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(d.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
              val metaLine = listOfNotNull(
                d.year.takeIf(String::isNotBlank),
                d.runtime.takeIf(String::isNotBlank),
                d.rating.takeIf(String::isNotBlank)?.let { "★ $it" },
              ).joinToString(" · ")
              if (metaLine.isNotBlank()) {
                Text(metaLine, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
              }
              if (d.genres.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                  d.genres.take(4).forEach { g ->
                    AssistChip(onClick = {}, label = { Text(g, style = MaterialTheme.typography.labelSmall) })
                  }
                }
              }
            }
          }
          d.episode?.let { ep ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                "S${ep.season}E${ep.episode} · ${ep.title}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
              )
              if (ep.airDate.isNotBlank()) {
                Text(ep.airDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
              ep.stillUrl?.let { url ->
                RemoteImage(
                  url = url,
                  modifier = Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(8.dp)),
                )
              }
              if (ep.overview.isNotBlank()) {
                Text(ep.overview, style = MaterialTheme.typography.bodySmall)
              }
            }
          }
          if (d.plot.isNotBlank()) {
            HorizontalDivider()
            Text("Overview", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(d.plot, style = MaterialTheme.typography.bodyMedium)
          }
          if (d.director.isNotBlank()) {
            Text(
              "Director: ${d.director}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          if (d.cast.isNotEmpty()) {
            Text("Cast", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              items(d.cast) { member ->
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  modifier = Modifier.width(68.dp),
                ) {
                  RemoteImage(
                    url = member.photoUrl,
                    modifier = Modifier.size(56.dp).clip(CircleShape),
                  )
                  Text(
                    member.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }
        }
        HorizontalDivider()
        Text("File details", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        Text(
          fileDetailsText,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close") }
    },
    dismissButton = {
      var searchingMatches by remember { mutableStateOf(false) }
      TextButton(
        enabled = !searchingMatches,
        onClick = {
          searchingMatches = true
          // Trigger match picker lookup.
          pickMatches = emptyList()
        },
      ) { Text("Wrong match?") }
      if (pickMatches != null && pickMatches!!.isEmpty()) {
        LaunchedEffect(fileName) {
          val matches = MediaDetailsClient.searchMatches(fileName, json)
          pickMatches = matches
          searchingMatches = false
        }
      }
    },
  )

  pickMatches?.takeIf { it.isNotEmpty() }?.let { matches ->
    AlertDialog(
      onDismissRequest = { pickMatches = null },
      title = { Text("Pick correct match") },
      text = {
        Column(
          modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          matches.take(8).forEach { hit ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clickable {
                  pickMatches = null
                  loading = true
                  details = null
                  MediaDetailsClient.rememberPick(context, fileName, hit.imdbId, hit.isSeries)
                  reloadTick++
                }
                .padding(vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(hit.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                  listOfNotNull(hit.year, if (hit.isSeries) "TV Series" else "Movie").joinToString(" · "),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      },
      confirmButton = {},
      dismissButton = { TextButton(onClick = { pickMatches = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun RemoteImage(url: String?, modifier: Modifier = Modifier) {
  val bmp by produceState<Bitmap?>(initialValue = null, url) {
    if (url.isNullOrBlank()) {
      value = null
      return@produceState
    }
    value = withContext(Dispatchers.IO) {
      runCatching {
        URL(url).openStream().use { BitmapFactory.decodeStream(it) }
      }.getOrNull()
    }
  }
  val img = bmp
  if (img != null) {
    Image(
      bitmap = img.asImageBitmap(),
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = modifier,
    )
  } else {
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
  }
}
