package live.mehiz.mpvkt.ui.privatefolder

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.privatefolder.PrivateVault
import live.mehiz.mpvkt.privatefolder.PrivateVideoItem
import live.mehiz.mpvkt.ui.home.HomeScreen
import live.mehiz.mpvkt.ui.player.PlayerActivity
import live.mehiz.mpvkt.ui.utils.LocalBackStack

/** Hidden 4-digit PIN pad dialog triggered by long-pressing "MPV UI" on home. */
@Composable
fun PrivatePinDialog(
  title: String,
  subtitle: String,
  onPinEntered: (String) -> Boolean,
  onDismiss: () -> Unit,
) {
  var pin by remember { mutableStateOf("") }
  var wrong by remember { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
          if (wrong) "Wrong PIN" else subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    text = {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          repeat(4) { i ->
            Box(
              modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(
                  if (i < pin.length) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.outlineVariant,
                ),
            )
          }
        }
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "DEL"))
        rows.forEach { row ->
          Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            row.forEach { key ->
              if (key.isEmpty()) {
                Box(modifier = Modifier.size(56.dp))
              } else {
                Surface(
                  modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .clickable {
                      wrong = false
                      if (key == "DEL") {
                        pin = pin.dropLast(1)
                      } else if (pin.length < 4) {
                        pin += key
                        if (pin.length == 4) {
                          val ok = onPinEntered(pin)
                          if (!ok) {
                            wrong = true
                            pin = ""
                          }
                        }
                      }
                    },
                  shape = CircleShape,
                  color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    if (key == "DEL") {
                      Icon(Icons.Default.Backspace, contentDescription = "Backspace")
                    } else {
                      Text(key, style = MaterialTheme.typography.titleLarge)
                    }
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Serializable
object PrivateFolderScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backstack = LocalBackStack.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PrivateVideoItem?>(null) }
    var renameText by remember { mutableStateOf("") }
    var exportProgress by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var pinAction by remember { mutableStateOf<String?>(null) } // "verify_change", "set_new", "verify_remove"

    val items = remember(refreshTick) { PrivateVault.listItems(context) }
    var launchingPlayer by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Leaving the folder or sending the app to the background locks it again.
    // Opening a private video inside PlayerActivity keeps it unlocked only during launch handoff.
    DisposableEffect(lifecycleOwner) {
      val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP && !launchingPlayer) {
          backstack.removeLastOrNull()
        } else if (event == Lifecycle.Event.ON_RESUME) {
          launchingPlayer = false
        }
      }
      lifecycleOwner.lifecycle.addObserver(observer)
      onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Private Folder") },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
          actions = {
            Box {
              IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "Vault options")
              }
              DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                  text = { Text("Change PIN") },
                  onClick = { menuOpen = false; pinAction = "verify_change" },
                )
                DropdownMenuItem(
                  text = { Text("Remove PIN") },
                  onClick = { menuOpen = false; pinAction = "verify_remove" },
                )
              }
            }
          },
        )
      },
    ) { padding ->
      Column(modifier = Modifier.fillMaxSize().padding(padding)) {
        exportProgress?.let { (name, pct) ->
          Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text("Moving out $name… $pct%", style = MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
          }
        }
        if (items.isEmpty()) {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
              "No private videos yet.\nLong-press a video on the home screen to move it here.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(items, key = { it.id }) { item ->
              var itemMenu by remember { mutableStateOf(false) }
              Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable {
                    runCatching {
                      launchingPlayer = true
                      val url = PrivateVault.startPlaybackProxy(context, item)
                      val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                        setClass(context, PlayerActivity::class.java)
                        putExtra(HomeScreen.EXTRA_IS_PRIVATE, true)
                        putExtra("title", item.originalName)
                      }
                      context.startActivity(intent)
                    }.onFailure {
                      launchingPlayer = false
                      Toast.makeText(context, "Could not open private video", Toast.LENGTH_LONG).show()
                    }
                  },
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                  Column(modifier = Modifier.weight(1f)) {
                    Text(item.originalName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                      ".mpvui encrypted · ${item.originalSize / (1024 * 1024)} MB",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Box {
                    IconButton(onClick = { itemMenu = true }) {
                      Icon(Icons.Default.MoreVert, contentDescription = "Options")
                    }
                    DropdownMenu(expanded = itemMenu, onDismissRequest = { itemMenu = false }) {
                      DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.LockOpen, null) },
                        text = { Text("Move back out") },
                        onClick = {
                          itemMenu = false
                          exportProgress = item.originalName to 0
                          scope.launch {
                            try {
                              PrivateVault.exportVideo(context, item) { pct ->
                                exportProgress = item.originalName to pct
                              }
                              Toast.makeText(context, "Restored to Movies/", Toast.LENGTH_SHORT).show()
                              refreshTick++
                            } catch (t: Throwable) {
                              Toast.makeText(context, "Failed: ${t.message}", Toast.LENGTH_LONG).show()
                            } finally {
                              exportProgress = null
                            }
                          }
                        },
                      )
                      DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) },
                        text = { Text("Rename") },
                        onClick = {
                          itemMenu = false
                          renameText = item.originalName
                          renameTarget = item
                        },
                      )
                      DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                        text = { Text("Delete permanently") },
                        onClick = {
                          itemMenu = false
                          PrivateVault.deleteItem(context, item)
                          refreshTick++
                          Toast.makeText(context, "Deleted permanently", Toast.LENGTH_SHORT).show()
                        },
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

    renameTarget?.let { target ->
      AlertDialog(
        onDismissRequest = { renameTarget = null },
        title = { Text("Rename private video") },
        text = {
          OutlinedTextField(value = renameText, onValueChange = { renameText = it }, singleLine = true)
        },
        confirmButton = {
          TextButton(onClick = {
            PrivateVault.renameItem(context, target, renameText)
            renameTarget = null
            refreshTick++
          }) { Text("Save") }
        },
        dismissButton = {
          TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
        },
      )
    }

    when (pinAction) {
      "verify_change" -> PrivatePinDialog(
        title = "Current PIN",
        subtitle = "Enter current 4-digit PIN",
        onPinEntered = { entered ->
          if (PrivateVault.verifyPin(context, entered)) {
            pinAction = "set_new"
            true
          } else {
            false
          }
        },
        onDismiss = { pinAction = null },
      )
      "set_new" -> PrivatePinDialog(
        title = "New PIN",
        subtitle = "Choose a new 4-digit PIN",
        onPinEntered = { entered ->
          PrivateVault.setPin(context, entered)
          Toast.makeText(context, "PIN updated", Toast.LENGTH_SHORT).show()
          pinAction = null
          true
        },
        onDismiss = { pinAction = null },
      )
      "verify_remove" -> PrivatePinDialog(
        title = "Remove PIN",
        subtitle = "Enter current PIN to remove lock",
        onPinEntered = { entered ->
          if (PrivateVault.verifyPin(context, entered)) {
            PrivateVault.removePin(context)
            Toast.makeText(context, "PIN removed", Toast.LENGTH_SHORT).show()
            pinAction = null
            backstack.removeLastOrNull()
            true
          } else {
            false
          }
        },
        onDismiss = { pinAction = null },
      )
    }
  }
}
