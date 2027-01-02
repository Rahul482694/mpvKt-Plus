package live.mehiz.mpvkt.ui.player.controls.components.sheets

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.presentation.components.PlayerSheet
import live.mehiz.mpvkt.presentation.components.WyzieKeyForm
import live.mehiz.mpvkt.subs.SubtitleException
import live.mehiz.mpvkt.subs.TitleHit
import live.mehiz.mpvkt.subs.WyzieSub
import live.mehiz.mpvkt.subs.WyzieSubtitles
import live.mehiz.mpvkt.ui.theme.spacing
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online subtitle search through Wyzie Subs, opened from the player's subtitle sheet.
 * The flow matches the VidHub mpv build: title search, Cinemeta match, then Wyzie subtitles.
 */
@Composable
fun WyzieSubtitlesSheet(
  wyzie: WyzieSubtitles,
  mediaTitle: String,
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val guess = remember(mediaTitle) { wyzie.seasonEpisode(mediaTitle) }
  var query by remember(mediaTitle) { mutableStateOf(wyzie.suggestedQuery(mediaTitle)) }
  var hits by remember(mediaTitle) { mutableStateOf<List<TitleHit>?>(null) }
  var hit by remember(mediaTitle) { mutableStateOf<TitleHit?>(null) }
  var season by remember(mediaTitle) { mutableStateOf((guess?.first ?: 1).toString()) }
  var episode by remember(mediaTitle) { mutableStateOf((guess?.second ?: 1).toString()) }
  var results by remember(mediaTitle) { mutableStateOf<List<WyzieSub>?>(null) }
  var loading by remember(mediaTitle) { mutableStateOf(false) }
  var busyId by remember(mediaTitle) { mutableStateOf<String?>(null) }
  var error by remember(mediaTitle) { mutableStateOf<String?>(null) }
  var searchJob by remember(mediaTitle) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  val storedKey by wyzie.keyPreference().collectAsState()
  val needsKey = storedKey.isBlank()
  var showKeyEditor by remember { mutableStateOf(false) }
  val searchFailed = stringResource(R.string.wyzie_search_failed)
  val downloadFailed = stringResource(R.string.wyzie_download_failed)

  fun findTitles() {
    searchJob?.cancel()
    searchJob = scope.launch {
      loading = true
      error = null
      hit = null
      results = null
      try {
        hits = wyzie.searchTitles(query)
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: SubtitleException) {
        error = e.message
      } catch (e: Exception) {
        error = e.message ?: searchFailed
      } finally {
        loading = false
      }
    }
  }

  fun findSubs(chosen: TitleHit) {
    searchJob?.cancel()
    searchJob = scope.launch {
      loading = true
      error = null
      try {
        results = wyzie.searchSubtitles(
          hit = chosen,
          season = if (chosen.isSeries) season.toIntOrNull() else null,
          episode = if (chosen.isSeries) episode.toIntOrNull() else null,
          mediaTitle = mediaTitle,
        )
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: SubtitleException) {
        error = e.message
      } catch (e: Exception) {
        error = e.message ?: searchFailed
      } finally {
        loading = false
      }
    }
  }

  PlayerSheet(onDismissRequest) {
    Column(
      modifier = modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = MaterialTheme.spacing.medium)
        .padding(bottom = MaterialTheme.spacing.large),
      verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = MaterialTheme.spacing.medium),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          stringResource(R.string.player_sheets_wyzie_title),
          style = MaterialTheme.typography.titleMedium,
        )
        if (!needsKey) {
          TextButton(onClick = { showKeyEditor = !showKeyEditor }) {
            Text(if (showKeyEditor) "Hide key" else "Manage key")
          }
        }
      }

      if (needsKey || showKeyEditor) {
        if (needsKey) {
          Text(stringResource(R.string.wyzie_no_key_hint), style = MaterialTheme.typography.bodyMedium)
        }
        WyzieKeyForm(
          key = storedKey,
          onSave = { key ->
            wyzie.saveKey(key)
            val removed = key.trim().isEmpty()
            if (removed) {
              results = null
              showKeyEditor = false
              Toast.makeText(context, "Wyzie API key removed", Toast.LENGTH_SHORT).show()
            } else {
              showKeyEditor = false
              Toast.makeText(context, R.string.wyzie_key_saved, Toast.LENGTH_SHORT).show()
            }
          },
        )
      }

      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        label = { Text(stringResource(R.string.wyzie_query_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      Button(onClick = { findTitles() }, enabled = !loading && query.isNotBlank()) {
        if (loading && hit == null) {
          CircularProgressIndicator(
            Modifier.size(18.dp),
            color = androidx.compose.material3.LocalContentColor.current,
            strokeWidth = 2.dp,
          )
        } else {
          Text(stringResource(R.string.wyzie_find_title))
        }
      }
      error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

      val chosen = hit
      if (chosen == null) {
        hits?.let { list ->
          if (list.isEmpty()) Text(stringResource(R.string.wyzie_no_titles))
          list.forEach { title ->
            TitleRow(title) {
              if (!loading) {
                hit = title
                if (!title.isSeries) findSubs(title)
              }
            }
          }
        }
      } else {
        Text(
          "${chosen.name}${chosen.year?.let { " ($it)" } ?: ""}",
          style = MaterialTheme.typography.titleMedium,
        )
        if (chosen.isSeries) {
          Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller)) {
            OutlinedTextField(
              value = season,
              onValueChange = { season = it.filter(Char::isDigit) },
              label = { Text(stringResource(R.string.wyzie_season)) },
              singleLine = true,
              modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
              value = episode,
              onValueChange = { episode = it.filter(Char::isDigit) },
              label = { Text(stringResource(R.string.wyzie_episode)) },
              singleLine = true,
              modifier = Modifier.weight(1f),
            )
          }
          Button(onClick = { findSubs(chosen) }, enabled = !loading) {
            Text(stringResource(R.string.wyzie_find_subs))
          }
        }
        TextButton(onClick = { searchJob?.cancel(); loading = false; hit = null; results = null }) {
          Text(stringResource(R.string.wyzie_pick_another))
        }
        if (loading) {
          CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        results?.let { list ->
          if (list.isEmpty()) Text(stringResource(R.string.wyzie_no_subs))
          list.take(60).forEach { sub ->
            SubtitleRow(
              sub = sub,
              busy = busyId == sub.id,
              enabled = busyId == null,
              onClick = {
                scope.launch {
                  busyId = sub.id
                  error = null
                  try {
                    val saved = wyzie.downloadAndLoad(sub, mediaTitle)
                    Toast.makeText(
                      context,
                      if (saved.besideVideo) {
                        "Subtitle saved beside video: ${saved.file.name}"
                      } else {
                        "Saved in app folder: ${saved.file.name}"
                      },
                      Toast.LENGTH_LONG,
                    ).show()
                    onDismissRequest()
                  } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                  } catch (e: Exception) {
                    error = e.message ?: downloadFailed
                  } finally {
                    busyId = null
                  }
                }
              },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun TitleRow(title: TitleHit, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(vertical = MaterialTheme.spacing.smaller),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
  ) {
    PosterImage(title.poster, Modifier.width(40.dp).height(58.dp))
    Column(Modifier.weight(1f)) {
      Text(title.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(
        buildString {
          append(
            stringResource(if (title.isSeries) R.string.wyzie_series else R.string.wyzie_movie),
          )
          title.year?.let { append(" · $it") }
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun SubtitleRow(sub: WyzieSub, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(enabled = enabled, onClick = onClick)
      .padding(vertical = MaterialTheme.spacing.smaller),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
  ) {
    Column(Modifier.weight(1f)) {
      Text(
        sub.release.ifBlank { sub.fileName }.ifBlank { sub.display },
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        buildString {
          append(sub.display)
          append(" · ${sub.format.uppercase()}")
          if (sub.hearingImpaired) append(" · HI")
          if (sub.downloads > 0) append(" · ${sub.downloads} downloads")
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (busy) {
      CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    } else {
      Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.wyzie_download))
    }
  }
}

/** The match's poster, fetched straight from Cinemeta. No image library needed for a 40x58 thumb. */
@Composable
private fun PosterImage(url: String?, modifier: Modifier = Modifier) {
  var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
  LaunchedEffect(url) {
    if (url.isNullOrBlank()) return@LaunchedEffect
    bitmap = withContext(Dispatchers.IO) {
      runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
          connectTimeout = 10_000
          readTimeout = 10_000
          setRequestProperty("User-Agent", "MPV-UI/1.0")
        }
        connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
      }.getOrNull()
    }
  }
  val image = bitmap
  if (image != null) {
    Image(
      bitmap = image,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = modifier.clip(RoundedCornerShape(6.dp)),
    )
  } else {
    Box(
      modifier = modifier
        .clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant),
    )
  }
}

/** The row in the subtitle sheet that opens the online search. */
@Composable
fun WyzieDownloadRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .height(48.dp)
      .padding(start = MaterialTheme.spacing.medium),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
  ) {
    Icon(Icons.Rounded.Download, null, modifier = Modifier.size(28.dp))
    Text(stringResource(R.string.player_sheets_wyzie_download))
    Spacer(Modifier.weight(1f))
  }
}
