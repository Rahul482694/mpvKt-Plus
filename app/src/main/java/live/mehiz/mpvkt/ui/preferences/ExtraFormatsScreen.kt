package live.mehiz.mpvkt.ui.preferences

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.formats.ExtraFormatPacks
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.ui.utils.LocalBackStack

@Serializable
object ExtraFormatsScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    val progressMap = remember { mutableStateMapOf<String, Int>() }

    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Extra format support") },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
        )
      },
    ) { padding ->
      LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item {
          Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text("Included in base app", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
              Text(
                ExtraFormatPacks.BASE_FORMATS_SUMMARY,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
        item {
          Text(
            "Optional downloadable packs (free & open-source, survive app updates)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
          )
        }
        items(ExtraFormatPacks.allPacks, key = { "${it.id}:$refreshTick" }) { pack ->
          val installed = ExtraFormatPacks.isInstalled(context, pack)
          val busyProgress = progressMap[pack.id]
          Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(pack.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                  if (installed) "Installed" else pack.approxSizeLabel,
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
              Text(
                "${pack.summary}\nLicense: ${pack.license}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              if (busyProgress != null) {
                LinearProgressIndicator(
                  progress = { busyProgress / 100f },
                  modifier = Modifier.fillMaxWidth(),
                )
              }
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!installed) {
                  Button(
                    enabled = busyProgress == null,
                    onClick = {
                      progressMap[pack.id] = 0
                      scope.launch {
                        try {
                          ExtraFormatPacks.downloadPack(context, pack) { progressMap[pack.id] = it }
                          Toast.makeText(context, "${pack.title} installed", Toast.LENGTH_SHORT).show()
                        } catch (t: Throwable) {
                          Toast.makeText(context, "Download failed: ${t.message}", Toast.LENGTH_LONG).show()
                        } finally {
                          progressMap.remove(pack.id)
                          refreshTick++
                        }
                      }
                    },
                  ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Text("  Download (${pack.approxSizeLabel})")
                  }
                } else {
                  OutlinedButton(
                    onClick = {
                      ExtraFormatPacks.deletePack(context, pack)
                      refreshTick++
                      Toast.makeText(context, "Removed ${pack.title}", Toast.LENGTH_SHORT).show()
                    },
                  ) {
                    Icon(Icons.Default.Delete, contentDescription = null)
                    Text("  Delete pack")
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
