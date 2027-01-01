package live.mehiz.mpvkt.ui.preferences

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.server.LocalMediaServer
import live.mehiz.mpvkt.server.LocalMediaServerService
import live.mehiz.mpvkt.server.MdnsResponder
import live.mehiz.mpvkt.ui.utils.LocalBackStack

@Serializable
object LocalServerPreferencesScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    val serverState by LocalMediaServerService.state.collectAsState()
    var nameInput by remember { mutableStateOf(LocalMediaServerService.savedName(context)) }
    val cleanPreview = remember(nameInput) { MdnsResponder.sanitizeHostLabel(nameInput) }
    val hasWifiLan = remember(serverState.running, serverState.lanFallbackUrl) {
      serverState.lanFallbackUrl != null || MdnsResponder.findLanIpv4() != null
    }

    fun copyUrl(url: String) {
      val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      cb?.setPrimaryClip(ClipData.newPlainText("Local server URL", url))
      Toast.makeText(context, "Copied: $url", Toast.LENGTH_SHORT).show()
    }

    fun openUrl(url: String) {
      runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
      }.onFailure {
        Toast.makeText(context, "No browser found to open $url", Toast.LENGTH_SHORT).show()
      }
    }

    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Local server") },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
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
          .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // Master toggle card
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(
            containerColor = if (serverState.running) {
              MaterialTheme.colorScheme.primaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceContainerHigh
            },
          ),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.weight(1f),
            ) {
              Icon(
                imageVector = Icons.Outlined.WifiTethering,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
              )
              Column {
                Text(
                  text = if (serverState.running) "Broadcasting videos" else "Start local server",
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                  text = if (serverState.running) {
                    val unit = if (serverState.videoCount == 1) "video" else "videos"
                    "${serverState.videoCount} $unit · Read-only · No password"
                  } else {
                    "Share all videos on your Wi-Fi or hotspot"
                  },
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
            Switch(
              checked = serverState.running,
              onCheckedChange = { enable ->
                if (enable) {
                  val clean = LocalMediaServerService.saveName(context, nameInput)
                  nameInput = clean
                  LocalMediaServerService.start(context, clean)
                } else {
                  LocalMediaServerService.stop(context)
                }
              },
            )
          }
        }

        // Custom name configuration
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = "Custom network name",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
          )
          OutlinedTextField(
            value = nameInput,
            onValueChange = { nameInput = it },
            singleLine = true,
            label = { Text("Server name") },
            supportingText = {
              Text("Broadcast address: http://$cleanPreview.local:${if (serverState.running) serverState.port else LocalMediaServer.DEFAULT_PORT}")
            },
            modifier = Modifier.fillMaxWidth(),
          )
          Button(
            onClick = {
              val clean = LocalMediaServerService.saveName(context, nameInput)
              nameInput = clean
              if (serverState.running) {
                LocalMediaServerService.start(context, clean)
                Toast.makeText(context, "Updated name to $clean.local", Toast.LENGTH_SHORT).show()
              } else {
                Toast.makeText(context, "Saved name: $clean.local", Toast.LENGTH_SHORT).show()
              }
            },
            modifier = Modifier.align(Alignment.End),
          ) {
            Text(if (serverState.running) "Save & restart" else "Save name")
          }
        }

        // Live broadcast address card
        if (serverState.running) {
          val primaryUrl = serverState.lanFallbackUrl ?: serverState.mdnsUrl
          Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = "Open on any phone, TV, or browser on the same Wi-Fi:",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text = primaryUrl,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { copyUrl(primaryUrl) }) {
                  Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.size(6.dp))
                  Text("Copy link")
                }
                OutlinedButton(onClick = { openUrl(primaryUrl) }) {
                  Icon(Icons.Outlined.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.size(6.dp))
                  Text("Open")
                }
              }
              if (serverState.lanFallbackUrl != null) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = "Custom name: ${serverState.mdnsUrl}",
                      style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                      color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                      text = "Works on Mac, iPhone, Windows 10/11, Linux & Smart TVs (Android Chrome may not resolve .local names on the same phone).",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  IconButton(onClick = { copyUrl(serverState.mdnsUrl) }) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy .local link", modifier = Modifier.size(18.dp))
                  }
                }
              } else {
                Text(
                  text = "Connect to a Wi-Fi network or turn on your hotspot so other devices can reach this phone.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.error,
                )
              }
            }
          }
        } else if (!hasWifiLan) {
          Text(
            text = "Tip: Connect to Wi-Fi or turn on your hotspot before starting so nearby devices can connect.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        serverState.error?.let { err ->
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "Server error: $err",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(14.dp),
            )
          }
        }

        // Privacy / read-only guarantee card
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
          ),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = "How it works",
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
              text = "• Open to everyone on your local Wi-Fi or hotspot with no password.",
              style = MaterialTheme.typography.bodySmall,
            )
            Text(
              text = "• Strictly read-only: visitors can browse, search, and stream videos in any browser, TV, VLC, or mpv.",
              style = MaterialTheme.typography.bodySmall,
            )
            Text(
              text = "• Never edits, deletes, or renames your files, and never touches your watch history or playback progress.",
              style = MaterialTheme.typography.bodySmall,
            )
            Text(
              text = "• Uses port ${LocalMediaServer.DEFAULT_PORT} because unrooted Android apps cannot bind port 80.",
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
        Spacer(Modifier.height(16.dp))
      }
    }
  }
}
