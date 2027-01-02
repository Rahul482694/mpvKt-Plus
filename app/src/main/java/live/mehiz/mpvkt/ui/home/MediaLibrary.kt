package live.mehiz.mpvkt.ui.home

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.App
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.entities.PlaybackStateEntity
import live.mehiz.mpvkt.metadata.FullMediaDetails
import live.mehiz.mpvkt.metadata.MediaDetailsClient
import live.mehiz.mpvkt.privatefolder.PrivateVault
import live.mehiz.mpvkt.ui.metadata.FullMediaDetailsDialog
import live.mehiz.mpvkt.ui.theme.spacing
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.Long.signum
import java.text.StringCharacterIterator
import kotlin.math.abs
import kotlin.math.min

internal data class MediaSelectionBarState(
  val count: Int,
  val allSelected: Boolean,
  val canRename: Boolean,
  val isSingleWatched: Boolean,
  val onCancel: () -> Unit,
  val onToggleSelectAll: () -> Unit,
  val onShare: () -> Unit,
  val onDelete: () -> Unit,
  val onRename: () -> Unit,
  val onPlay: () -> Unit,
  val onPlayFromStart: (() -> Unit)?,
  val onMarkWatched: () -> Unit,
  val onMarkUnwatched: () -> Unit,
  val onFileInfo: () -> Unit,
  val onMoveToPrivate: (() -> Unit)?,
  val onAllowAllFiles: (() -> Unit)?,
)

internal data class MediaLibraryItem(
  val uri: Uri,
  val name: String,
  val size: Long,
  val dateModified: Long,
  val duration: Long?,
  val isVideo: Boolean,
  val width: Int = 0,
  val height: Int = 0,
  val mimeType: String? = null,
  val path: String? = null,
  // Real file on storage, when MediaStore tells us where it is. Delete and
  // rename act on this file and verify it, not only on the MediaStore row.
  val filePath: String? = null,
  val ownerPackage: String? = null,
  // True only when filePath came from MediaStore DATA (the real path).
  // A RELATIVE_PATH reconstruction can point at the wrong place, so it
  // must never decide whether a file is gone.
  val pathIsReal: Boolean = false,
)

private enum class HomeLayout { Grid, List, Folder }

private enum class HomeSort(val label: String, val ascLabel: String, val descLabel: String) {
  Date("Date", "Oldest first", "Newest first"),
  Name("Name", "A to Z", "Z to A"),
  Size("Size", "Smallest first", "Largest first"),
  Duration("Duration", "Shortest first", "Longest first"),
}

private enum class HomeFilter(val label: String) {
  All("All videos"),
  Unwatched("Unwatched"),
  InProgress("In progress"),
  Watched("Watched"),
}

private data class FolderEntry(
  val name: String,
  val fullPath: String,
  val videoCount: Int,
  val totalSize: Long,
  val latestModified: Long,
  val maxDuration: Long,
)

private sealed interface MediaLibraryState {
  data object Loading : MediaLibraryState
  data object NoPermission : MediaLibraryState
  data object Empty : MediaLibraryState
  data object Error : MediaLibraryState
  data class Loaded(val items: List<MediaLibraryItem>) : MediaLibraryState
}

private fun requiredPermissions(): Array<String> =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
  } else {
    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
  }

private fun hasMediaPermission(context: Context): Boolean {
  val granted = requiredPermissions().any {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
  }
  if (granted) return true
  // Android 14+ partial access: the user picked individual videos instead of all of them.
  return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
    ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    ) == PackageManager.PERMISSION_GRANTED
}

@Composable
internal fun MediaLibrary(
  modifier: Modifier = Modifier,
  onSelectionBarChange: (MediaSelectionBarState?) -> Unit = {},
) {
  val context = LocalContext.current
  val homePrefs = remember { context.getSharedPreferences("home", Context.MODE_PRIVATE) }
  var state by remember { mutableStateOf<MediaLibraryState>(MediaLibraryState.Loading) }
  var refreshKey by remember { mutableIntStateOf(0) }
  var query by remember { mutableStateOf("") }
  // mediaTitle -> lastPosition seconds, from the player's own playback state.
  var playbackPositions by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
  val scope = rememberCoroutineScope()
  var layout by remember {
    mutableStateOf(
      when (homePrefs.getString("layout", "grid")) {
        "list" -> HomeLayout.List
        "folder" -> HomeLayout.Folder
        else -> HomeLayout.Grid
      },
    )
  }
  var sortBy by remember {
    mutableStateOf(
      runCatching { HomeSort.valueOf(homePrefs.getString("sort", HomeSort.Date.name) ?: HomeSort.Date.name) }
        .getOrDefault(HomeSort.Date),
    )
  }
  var sortAsc by remember { mutableStateOf(homePrefs.getBoolean("sort_asc", false)) }
  var filterBy by remember {
    mutableStateOf(
      runCatching { HomeFilter.valueOf(homePrefs.getString("filter", HomeFilter.All.name) ?: HomeFilter.All.name) }
        .getOrDefault(HomeFilter.All),
    )
  }
  var currentFolder by rememberSaveable { mutableStateOf("") }
  var showViewMenu by remember { mutableStateOf(false) }
  var showSortMenu by remember { mutableStateOf(false) }
  var selectedUriList by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
  val selectedUris = selectedUriList.toSet()
  var infoItem by remember { mutableStateOf<MediaLibraryItem?>(null) }
  var fullDetailsTarget by remember { mutableStateOf<Triple<String, String, FullMediaDetails?>?>(null) }
  var moveToPrivateConfirmItem by remember { mutableStateOf<MediaLibraryItem?>(null) }
  var moveToPrivateProgress by remember { mutableStateOf<Pair<String, Int>?>(null) }
  val metadataJson = remember { Json { ignoreUnknownKeys = true } }
  var batchDeleteConfirmItems by remember { mutableStateOf<List<MediaLibraryItem>?>(null) }
  var batchDeleteReport by remember { mutableStateOf<String?>(null) }
  var renameItem by remember { mutableStateOf<MediaLibraryItem?>(null) }
  var renameText by remember { mutableStateOf("") }
  var pendingRenameUri by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRenameOldName by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRenamePath by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRenamePathReal by rememberSaveable { mutableStateOf(false) }
  var pendingRenameNewName by rememberSaveable { mutableStateOf<String?>(null) }
  fun setPendingRename(item: MediaLibraryItem?, newName: String?) {
    pendingRenameUri = item?.uri?.toString()
    pendingRenameOldName = item?.name
    pendingRenamePath = item?.filePath
    pendingRenamePathReal = item?.pathIsReal ?: false
    pendingRenameNewName = newName
  }
  fun pendingRenamePair(): Pair<MediaLibraryItem, String>? {
    val uri = pendingRenameUri ?: return null
    val newName = pendingRenameNewName ?: return null
    val item = MediaLibraryItem(
      uri = Uri.parse(uri), name = pendingRenameOldName ?: "", size = 0L,
      dateModified = 0, duration = null, isVideo = true,
      filePath = pendingRenamePath, pathIsReal = pendingRenamePathReal,
    )
    return item to newName
  }
  // Saveable batch delete queue so rotation or process death during an
  // Android 10/11+ consent dialog never loses remaining items or results.
  var pendingBatchItemsJson by rememberSaveable { mutableStateOf("") }
  var pendingBatchCurrentJson by rememberSaveable { mutableStateOf("") }
  var pendingBatchVerifyJson by rememberSaveable { mutableStateOf("") }
  var pendingBatchFailedJson by rememberSaveable { mutableStateOf("") }
  var pendingBatchCancelledCount by rememberSaveable { mutableIntStateOf(0) }
  var pendingBatchIsSystem by rememberSaveable { mutableStateOf(false) }
  var pendingBatchWaitingWrite by rememberSaveable { mutableStateOf(false) }
  fun clearBatchState() {
    pendingBatchItemsJson = ""
    pendingBatchCurrentJson = ""
    pendingBatchVerifyJson = ""
    pendingBatchFailedJson = ""
    pendingBatchCancelledCount = 0
    pendingBatchIsSystem = false
    pendingBatchWaitingWrite = false
  }
  fun serializeItems(items: List<MediaLibraryItem>): String =
    JSONArray().apply {
      items.forEach { item ->
        put(
          JSONObject()
            .put("uri", item.uri.toString())
            .put("name", item.name)
            .put("size", item.size)
            .put("path", item.filePath ?: "")
            .put("real", item.pathIsReal),
        )
      }
    }.toString()
  fun deserializeItems(raw: String): List<MediaLibraryItem> {
    if (raw.isBlank()) return emptyList()
    return try {
      val array = JSONArray(raw)
      (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        val uri = obj.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MediaLibraryItem(
          uri = Uri.parse(uri),
          name = obj.optString("name"),
          size = obj.optLong("size", 0L),
          dateModified = 0L,
          duration = null,
          isVideo = true,
          filePath = obj.optString("path").ifBlank { null },
          pathIsReal = obj.optBoolean("real", false),
        )
      }
    } catch (_: Exception) {
      emptyList()
    }
  }
  fun serializeFailures(items: List<Pair<String, String>>): String =
    JSONArray().apply {
      items.forEach { (name, reason) ->
        put(JSONObject().put("name", name).put("reason", reason))
      }
    }.toString()
  fun deserializeFailures(raw: String): List<Pair<String, String>> {
    if (raw.isBlank()) return emptyList()
    return try {
      val array = JSONArray(raw)
      (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        val name = obj.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        name to obj.optString("reason")
      }
    } catch (_: Exception) {
      emptyList()
    }
  }
  fun appendVerifyItem(item: MediaLibraryItem) {
    val updated = deserializeItems(pendingBatchVerifyJson) + item
    pendingBatchVerifyJson = serializeItems(updated)
  }
  fun appendFailure(name: String, reason: String) {
    val updated = deserializeFailures(pendingBatchFailedJson) + (name to reason)
    pendingBatchFailedJson = serializeFailures(updated)
  }
  fun deleteLog(stage: String, item: MediaLibraryItem?, detail: String) {
    android.util.Log.i(
      "mpvKtDelete",
      "stage=$stage uri=${item?.uri} collection=${item?.uri?.pathSegments?.getOrNull(1)} " +
        "name=${item?.name} size=${item?.size} realPath=${item?.pathIsReal} $detail",
    )
  }
  // Files-collection URIs (content://media/external/file/<id>) are not
  // accepted reliably by createDeleteRequest / the Android 10 consent
  // flow; the same id in the Video collection is.
  fun normalizedUri(item: MediaLibraryItem): Uri {
    val id = item.uri.lastPathSegment?.toLongOrNull() ?: return item.uri
    return if (item.uri.pathSegments.contains("file")) {
      ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    } else {
      item.uri
    }
  }

  // True only when BOTH the MediaStore entry and the real file are gone.
  // An error while checking means "not verified gone", never success:
  // on Android 10 deleting the MediaStore row can leave the file behind.
  fun realFile(item: MediaLibraryItem): File? =
    if (item.pathIsReal) item.filePath?.let { File(it) } else null

  fun rowGone(item: MediaLibraryItem): Boolean = try {
    context.contentResolver.query(
      normalizedUri(item), arrayOf(MediaStore.MediaColumns._ID), null, null, null,
    )?.use { !it.moveToFirst() } ?: false
  } catch (e: Exception) {
    deleteLog("row-check", item, "exception=${e.javaClass.simpleName}:${e.message}")
    false
  }

  fun isGone(item: MediaLibraryItem): Boolean {
    // Only a real DATA path can prove the file is gone; a reconstructed
    // RELATIVE_PATH may not exist even while the real file does.
    val file = realFile(item)
    if (file != null && file.exists()) return false
    return rowGone(item)
  }

  fun toast(text: String) {
    android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
  }

  fun finishBatchVerify(
    toVerify: List<MediaLibraryItem>,
    preFailed: List<Pair<String, String>>,
    cancelledCount: Int,
  ) {
    clearBatchState()
    selectedUriList = emptyList()
    scope.launch {
      val (deleted, verifyFailed) = withContext(Dispatchers.IO) {
        val goneList = mutableListOf<MediaLibraryItem>()
        val failedList = mutableListOf<Pair<String, String>>()
        val remaining = toVerify.toMutableList()
        val maxTries = if (toVerify.any { it.size > 500_000_000L }) 20 else 10
        var tries = 0
        while (remaining.isNotEmpty() && tries <= maxTries) {
          val iter = remaining.iterator()
          while (iter.hasNext()) {
            val item = iter.next()
            if (isGone(item)) {
              goneList += item
              iter.remove()
            }
          }
          if (remaining.isNotEmpty() && tries < maxTries) {
            kotlinx.coroutines.delay(500)
          }
          tries++
        }
        remaining.forEach { item ->
          val rGone = rowGone(item)
          val fExists = realFile(item)?.exists() == true
          val reason = when {
            rGone && fExists -> "library entry removed, file still in storage"
            fExists -> "file still in storage"
            else -> "not removed from MediaStore"
          }
          deleteLog("verify", item, "gone=false rowGone=$rGone fileExists=$fExists")
          failedList += item.name to reason
        }
        goneList.forEach { item ->
          deleteLog("verify", item, "gone=true rowGone=true fileExists=false")
          App.graph.playbackStateRepository.deleteByTitle(item.name)
          MediaDetailsClient.deleteCacheFor(context, item.name)
          NetworkHistory.list(context)
            .filter { it.url == item.uri.toString() }
            .forEach { NetworkHistory.remove(context, it.url) }
        }
        goneList to failedList
      }
      val allFailed = preFailed + verifyFailed
      val freed = deleted.sumOf { it.size }
      val totalAttempted = deleted.size + allFailed.size + cancelledCount
      when {
        allFailed.isEmpty() && cancelledCount == 0 && deleted.size == 1 ->
          toast("Permanently deleted, ${freed.asHumanReadableByteCountBin()} freed")
        allFailed.isEmpty() && cancelledCount == 0 && deleted.isNotEmpty() ->
          toast("Deleted ${deleted.size} files, ${freed.asHumanReadableByteCountBin()} freed")
        deleted.isEmpty() && allFailed.isEmpty() && cancelledCount > 0 ->
          toast(
            if (cancelledCount == 1) "Delete cancelled: file kept in storage"
            else "Delete cancelled: $cancelledCount files kept in storage",
          )
        allFailed.isNotEmpty() -> {
          val preview = allFailed.take(6).joinToString("\n") { (n, r) -> "• $n ($r)" }
          val more = if (allFailed.size > 6) "\n…and ${allFailed.size - 6} more." else ""
          val header = buildString {
            append("Deleted ${deleted.size} of $totalAttempted")
            if (deleted.isNotEmpty()) append(" (${freed.asHumanReadableByteCountBin()} freed)")
            append(".")
            if (cancelledCount > 0) append(" Cancelled: $cancelledCount.")
            append("\nCould not delete ${allFailed.size}:\n")
            append(preview)
            append(more)
          }
          batchDeleteReport = header
        }
        else ->
          toast(
            "Deleted ${deleted.size} of $totalAttempted (${freed.asHumanReadableByteCountBin()} freed). " +
              "Cancelled: $cancelledCount.",
          )
      }
      refreshKey++
    }
  }

  fun setPositionBatch(items: List<MediaLibraryItem>, seconds: Int?, after: () -> Unit = {}) {
    scope.launch {
      withContext(Dispatchers.IO) {
        val repo = App.graph.playbackStateRepository
        items.forEach { item ->
          if (seconds == null) {
            repo.deleteByTitle(item.name)
          } else {
            val old = repo.getVideoDataByTitle(item.name)
            repo.upsert(
              old?.copy(lastPosition = seconds) ?: PlaybackStateEntity(
                mediaTitle = item.name, lastPosition = seconds, playbackSpeed = 1.0,
                sid = -1, subDelay = 0, subSpeed = 1.0, secondarySid = -1,
                secondarySubDelay = 0, aid = -1, audioDelay = 0,
              ),
            )
          }
        }
      }
      refreshKey++
      after()
    }
  }

  fun setPosition(item: MediaLibraryItem, seconds: Int?, after: () -> Unit = {}) =
    setPositionBatch(listOf(item), seconds, after)

  fun hasWritePermission(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
      ) == PackageManager.PERMISSION_GRANTED

  // Broad access granted once, like VLC: after this, Delete needs only
  // the app's own confirmation and no per-file Android dialog.
  fun hasBroadAccess(): Boolean = when {
    // VLC-style all-files access, if the user opted in (Android 11+),
    // or MANAGE_MEDIA on Android 12+. Either one makes Delete/Rename
    // silent apart from the app's own confirmation.
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
      Environment.isExternalStorageManager() ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          MediaStore.canManageMedia(context))
    // Android 10: with requestLegacyExternalStorage=true + WRITE_EXTERNAL_STORAGE,
    // primary-storage files can be deleted directly; SD card or ROMs enforcing
    // scoped storage still fall back to RecoverableSecurityException consent.
    Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> false
    else -> hasWritePermission()
  }

  // True when Android will show its own consent dialog for this file, so
  // the app must not ask a second time before it.
  fun needsSystemConsent(item: MediaLibraryItem): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    if (hasBroadAccess()) return false
    if (item.ownerPackage != null && item.ownerPackage == context.packageName) return false
    return true
  }

  // Android 10 with requestLegacyExternalStorage=true deletes primary-storage
  // files directly via File.delete() once WRITE_EXTERNAL_STORAGE is granted
  // (auto-granted alongside READ_EXTERNAL_STORAGE in the same permission group).
  // Use this to show the app's confirmation dialog first so deletion is never silent.
  @Suppress("DEPRECATION")
  fun hasLegacyQWrite(item: MediaLibraryItem): Boolean =
    Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
      Environment.isExternalStorageLegacy() &&
      item.pathIsReal &&
      item.filePath?.let { path ->
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
        path.startsWith("$primaryRoot/") || path == primaryRoot
      } == true

  /**
   * Deletes the real file and MediaStore row safely across Android 7-16.
   * On API <= 29, if the real file still exists and File.delete() fails,
   * we do NOT delete the MediaStore row unless [allowRowDeleteIfFileRemains]
   * is true (post-consent scoped-storage unlink where MediaProvider deletes
   * the backing file itself), preventing ghost files disappearing from the list.
   */
  fun deleteFileAndRow(
    item: MediaLibraryItem,
    stage: String,
    allowRowDeleteIfFileRemains: Boolean = false,
  ): String {
    val file = realFile(item)
    val fileBefore = file?.exists()
    var rows = -1
    var error = ""
    var fileDeleted: Boolean? = null
    fun deleteRealFile() {
      if (file != null && file.exists()) {
        fileDeleted = try {
          file.delete()
        } catch (e: Exception) {
          error = (error + " file:${e.javaClass.simpleName}:${e.message}").trim()
          false
        }
      }
    }
    fun deleteRow() {
      var lastException: Exception? = null
      for (uri in listOf(normalizedUri(item), item.uri).distinct()) {
        try {
          val deleted = context.contentResolver.delete(uri, null, null)
          if (rows < 0) rows = deleted else rows += deleted
          if (deleted > 0) break
        } catch (e: Exception) {
          if (e is RecoverableSecurityException || e.javaClass.name.endsWith("RecoverableSecurityException")) {
            deleteLog(stage, item, "rows=$rows fileBefore=$fileBefore fileDeleted=$fileDeleted rse")
            throw e
          }
          lastException = e
        }
      }
      if (rows <= 0 && lastException != null) {
        error = (error + " row:${lastException.javaClass.simpleName}:${lastException.message}").trim()
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
      Environment.isExternalStorageManager()
    ) {
      deleteRow()
      deleteRealFile()
    } else {
      deleteRealFile()
      val fileStillExists = file != null && file.exists()
      if (!fileStillExists || allowRowDeleteIfFileRemains) {
        deleteRow()
      }
      if (file != null && !file.exists()) {
        android.media.MediaScannerConnection.scanFile(
          context, arrayOf(file.absolutePath), null, null,
        )
      }
    }
    val diag = "stage=$stage rows=$rows fileBefore=$fileBefore " +
      "fileDeleted=$fileDeleted fileAfter=${file?.exists()}" +
      if (error.isEmpty()) "" else " error=$error"
    deleteLog(stage, item, diag)
    return diag
  }

  fun recoverableFrom(e: Throwable): RecoverableSecurityException? {
    var cause: Throwable? = e
    while (cause != null) {
      if (cause is RecoverableSecurityException) return cause
      cause = cause.cause
    }
    return null
  }

  /**
   * Consent IntentSender from a delete/update failure, or null.
   *
   * v1.1.11 log (Galaxy A7, Android 10): MediaStore threw an exception
   * whose simple name is RecoverableSecurityException, yet the typed
   * `is RecoverableSecurityException` check in recoverableFrom did not
   * match it, so the sender was never extracted, the Allow dialog never
   * launched, and verify timed out 5 s later with the file untouched.
   * Whatever the class-identity mismatch on that build/device, do not
   * rely on the typed check alone: also match by class name anywhere in
   * the cause chain and pull getUserAction().getActionIntent()
   * .getIntentSender() reflectively.
   */
  fun consentSenderFrom(e: Throwable, item: MediaLibraryItem?): android.content.IntentSender? {
    recoverableFrom(e)?.let { return it.userAction.actionIntent.intentSender }
    var cause: Throwable? = e
    while (cause != null) {
      if (cause.javaClass.name.endsWith("RecoverableSecurityException")) {
        deleteLog(
          "consent-extract", item,
          "typed check missed ${cause.javaClass.name}; trying reflection",
        )
        return try {
          val userAction = cause.javaClass.getMethod("getUserAction").invoke(cause)
          val actionIntent = userAction.javaClass.getMethod("getActionIntent").invoke(userAction)
          actionIntent.javaClass.getMethod("getIntentSender").invoke(actionIntent)
            as? android.content.IntentSender
        } catch (re: Exception) {
          deleteLog(
            "consent-extract", item,
            "reflection failed ${re.javaClass.simpleName}:${re.message}",
          )
          null
        }
      }
      cause = cause.cause
    }
    return null
  }

  suspend fun migratePlaybackState(oldName: String, newName: String) {
    if (oldName == newName) return
    withContext(Dispatchers.IO) {
      MediaDetailsClient.renameCache(context, oldName, newName)
      val repo = App.graph.playbackStateRepository
      val old = repo.getVideoDataByTitle(oldName)
      if (old != null) {
        repo.upsert(old.copy(mediaTitle = newName))
        repo.deleteByTitle(oldName)
      }
    }
  }

  var executeBatchDelete: (List<MediaLibraryItem>) -> Unit = {}
  var processNextBatchItem: () -> Unit = {}

  val deleteLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.StartIntentSenderForResult(),
  ) { result ->
    val wasSystemBatch = pendingBatchIsSystem
    if (wasSystemBatch) {
      val batch = deserializeItems(pendingBatchItemsJson)
      deleteLog("consent-result", batch.firstOrNull(), "systemBatch=${batch.size} resultCode=${result.resultCode}")
      if (result.resultCode == android.app.Activity.RESULT_OK) {
        finishBatchVerify(batch, emptyList(), cancelledCount = 0)
      } else {
        clearBatchState()
        toast(
          if (batch.size == 1) "Delete cancelled: file kept in storage"
          else "Delete cancelled: ${batch.size} files kept in storage",
        )
        refreshKey++
      }
      return@rememberLauncherForActivityResult
    }
    // Android 10 per-file consent continuation inside a batch.
    val current = deserializeItems(pendingBatchCurrentJson).firstOrNull()
    pendingBatchCurrentJson = ""
    deleteLog("consent-result", current, "resultCode=${result.resultCode}")
    if (current != null) {
      if (result.resultCode == android.app.Activity.RESULT_OK) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          appendVerifyItem(current)
          processNextBatchItem()
        } else {
          // Android 10 consent grants permission for this URI. Try real file first,
          // then allow MediaStore row delete so MediaProvider can unlink it under scoped storage.
          scope.launch {
            val err = withContext(Dispatchers.IO) {
              try {
                deleteFileAndRow(current, "post-consent", allowRowDeleteIfFileRemains = true)
                null
              } catch (e: Exception) {
                "${e.javaClass.simpleName}: ${e.message}"
              }
            }
            if (err != null) {
              appendFailure(current.name, err)
            } else {
              appendVerifyItem(current)
            }
            processNextBatchItem()
          }
        }
      } else {
        pendingBatchCancelledCount += 1
        processNextBatchItem()
      }
    } else {
      processNextBatchItem()
    }
  }

  fun launchConsent(item: MediaLibraryItem, sender: android.content.IntentSender, stage: String) {
    pendingBatchIsSystem = false
    pendingBatchCurrentJson = serializeItems(listOf(item))
    deleteLog("consent-launch", item, "from=$stage")
    try {
      deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
    } catch (e: Exception) {
      deleteLog("consent-launch", item, "launch failed ${e.javaClass.simpleName}:${e.message}")
      pendingBatchCurrentJson = ""
      appendFailure(item.name, "consent dialog failed: ${e.message ?: e.javaClass.simpleName}")
      processNextBatchItem()
    }
  }

  val writePermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    val wasWaiting = pendingBatchWaitingWrite
    pendingBatchWaitingWrite = false
    val queued = deserializeItems(pendingBatchItemsJson)
    deleteLog("write-permission", queued.firstOrNull(), "count=${queued.size} granted=$granted")
    if (!wasWaiting || queued.isEmpty()) return@rememberLauncherForActivityResult
    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
      processNextBatchItem()
    } else if (granted) {
      processNextBatchItem()
    } else {
      clearBatchState()
      toast("Storage permission needed to delete files")
      refreshKey++
    }
  }

  val writeLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.StartIntentSenderForResult(),
  ) { result ->
    val pending = pendingRenamePair()
    setPendingRename(null, null)
    if (result.resultCode == android.app.Activity.RESULT_OK && pending != null) {
      scope.launch {
        val resolved = resolvedRenameName(pending.first, pending.second)
        val ok = resolved != null && withContext(Dispatchers.IO) {
          renameFile(context, pending.first, resolved, allowMediaStoreFallback = true)
        }
        if (ok && resolved != null) migratePlaybackState(pending.first.name, resolved)
        toast(if (ok) "Renamed" else "Rename failed")
        selectedUriList = emptyList()
        refreshKey++
      }
    } else if (pending != null) {
      toast("Rename cancelled")
      refreshKey++
    }
  }

  fun launchSystemBatchDelete(items: List<MediaLibraryItem>): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || items.isEmpty()) return false
    val uris = items.map(::normalizedUri).distinct()
    return try {
      val sender = MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender
      clearBatchState()
      pendingBatchIsSystem = true
      pendingBatchItemsJson = serializeItems(items)
      deleteLog("system-delete-launch", items.first(), "count=${uris.size}")
      deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
      true
    } catch (e: Exception) {
      clearBatchState()
      deleteLog(
        "system-delete-launch", items.firstOrNull(),
        "count=${uris.size} error=${e.javaClass.simpleName}:${e.message}",
      )
      false
    }
  }

  processNextBatchItem = next@{
    val remaining = deserializeItems(pendingBatchItemsJson)
    if (remaining.isEmpty()) {
      finishBatchVerify(
        toVerify = deserializeItems(pendingBatchVerifyJson),
        preFailed = deserializeFailures(pendingBatchFailedJson),
        cancelledCount = pendingBatchCancelledCount,
      )
      return@next
    }
    scope.launch {
      val queue = remaining.toMutableList()
      while (queue.isNotEmpty()) {
        val item = queue.removeAt(0)
        pendingBatchItemsJson = serializeItems(queue)
        var sender: android.content.IntentSender? = null
        var failureReason: String? = null
        var shouldVerify = false
        withContext(Dispatchers.IO) {
          if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            val file = realFile(item)
            if (file != null && file.exists()) {
              val deleted = try {
                file.delete()
              } catch (e: Exception) {
                deleteLog("legacy-q-file", item, "error=${e.javaClass.simpleName}:${e.message}")
                false
              }
              if (deleted && !file.exists()) {
                // Real file is gone: clean up the MediaStore row and verify.
                deleteFileAndRow(item, "legacy-q-cleanup")
                shouldVerify = true
                return@withContext
              }
            }
            // Real file still exists (e.g. SD card or scoped storage): ask for
            // RecoverableSecurityException consent instead of deleting the row blindly.
            val fileStillExists = file != null && file.exists()
            try {
              if (fileStillExists) {
                // Only probe MediaStore for RecoverableSecurityException if legacy File.delete failed;
                // never treat a surviving real file as deleted.
                val rows = context.contentResolver.delete(normalizedUri(item), null, null)
                deleteLog("consent-attempt", item, "rows=$rows fileExists=${file?.exists()}")
                if (file?.exists() == true) {
                  failureReason = "library entry removed, file still in storage"
                } else {
                  shouldVerify = true
                }
              } else {
                deleteFileAndRow(item, "legacy-q-row-only")
                shouldVerify = true
              }
            } catch (e: Exception) {
              sender = consentSenderFrom(e, item)
              if (sender == null) {
                failureReason = e.message ?: e.javaClass.simpleName
              }
            }
          } else {
            // API < 29 or API >= 30 with broad access: real file first, never drop row while file exists.
            try {
              deleteFileAndRow(item, "direct")
              if (realFile(item)?.exists() == true) {
                failureReason = "file still in storage"
              } else {
                shouldVerify = true
              }
            } catch (e: Exception) {
              sender = consentSenderFrom(e, item)
              if (sender == null) {
                failureReason = e.message ?: e.javaClass.simpleName
              }
            }
          }
        }
        when {
          sender != null -> {
            launchConsent(item, sender!!, "batch")
            return@launch
          }
          shouldVerify -> appendVerifyItem(item)
          else -> appendFailure(item.name, failureReason ?: "could not delete")
        }
      }
      finishBatchVerify(
        toVerify = deserializeItems(pendingBatchVerifyJson),
        preFailed = deserializeFailures(pendingBatchFailedJson),
        cancelledCount = pendingBatchCancelledCount,
      )
    }
  }

  executeBatchDelete = exec@{ items ->
    if (items.isEmpty()) return@exec
    clearBatchState()
    pendingBatchItemsJson = serializeItems(items)
    deleteLog("batch-start", items.first(), "count=${items.size} sdk=${Build.VERSION.SDK_INT}")
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !hasWritePermission()) {
      pendingBatchWaitingWrite = true
      writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
      return@exec
    }
    processNextBatchItem()
  }

  fun requestBatchDelete(items: List<MediaLibraryItem>) {
    if (items.isEmpty()) return
    // Android 11+ without broad access: ONE system delete dialog for ALL selected files.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && items.any(::needsSystemConsent)) {
      if (launchSystemBatchDelete(items)) return
    }
    // Android 10 (legacy storage), Android 7-9, or Android 11+ with broad access:
    // ONE app confirmation showing count and total size.
    val onlyQConsent = Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && items.none(::hasLegacyQWrite)
    if (onlyQConsent) {
      executeBatchDelete(items)
    } else {
      batchDeleteConfirmItems = items
    }
  }

  fun shareItems(items: List<MediaLibraryItem>) {
    if (items.isEmpty()) return
    try {
      val intent = if (items.size == 1) {
        val item = items.first()
        Intent(Intent.ACTION_SEND).apply {
          type = item.mimeType ?: "video/*"
          putExtra(Intent.EXTRA_STREAM, item.uri)
          clipData = ClipData.newUri(context.contentResolver, item.name, item.uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      } else {
        val mimes = items.mapNotNull { it.mimeType }.distinct()
        val mimeType = if (mimes.size == 1) mimes.first() else "video/*"
        val uris = ArrayList(items.map { it.uri })
        val clip = ClipData.newUri(context.contentResolver, items.first().name, items.first().uri).apply {
          items.drop(1).forEach { addItem(ClipData.Item(it.uri)) }
        }
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
          type = mimeType
          putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
          clipData = clip
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      }
      val title = if (items.size == 1) items.first().name else "Share ${items.size} videos"
      context.startActivity(Intent.createChooser(intent, title))
    } catch (_: Exception) {
      toast("Could not open share sheet")
    }
  }

  fun doRename(item: MediaLibraryItem, rawNewName: String) {
    val newName = resolvedRenameName(item, rawNewName)
    if (newName == null) {
      toast("Invalid name")
      return
    }
    scope.launch {
      val ok = withContext(Dispatchers.IO) { renameFile(context, item, newName) }
      if (ok) {
        migratePlaybackState(item.name, newName)
        toast("Renamed")
        refreshKey++
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        var launched = false
        for (uri in listOf(normalizedUri(item), item.uri).distinct()) {
          try {
            val sender = MediaStore.createWriteRequest(
              context.contentResolver, listOf(uri),
            ).intentSender
            setPendingRename(item, newName)
            writeLauncher.launch(IntentSenderRequest.Builder(sender).build())
            launched = true
            break
          } catch (_: Exception) {
          }
        }
        if (!launched) {
          toast("Rename failed")
          refreshKey++
        }
      } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
        var sender: android.content.IntentSender? = null
        val updated = withContext(Dispatchers.IO) {
          try {
            val values = ContentValues().apply {
              put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
            }
            context.contentResolver.update(normalizedUri(item), values, null, null) > 0
          } catch (e: Exception) {
            sender = consentSenderFrom(e, item)
            false
          }
        }
        when {
          updated -> {
            migratePlaybackState(item.name, newName)
            toast("Renamed")
            refreshKey++
          }
          sender != null -> {
            setPendingRename(item, newName)
            try {
              writeLauncher.launch(IntentSenderRequest.Builder(sender!!).build())
            } catch (_: Exception) {
              setPendingRename(null, null)
              toast("Rename failed")
              refreshKey++
            }
          }
          else -> {
            toast("Rename failed")
            refreshKey++
          }
        }
      } else {
        toast("Rename failed")
        refreshKey++
      }
    }
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions(),
  ) {
    refreshKey++
  }

  // Pick up new files and permission changes when coming back to the home screen.
  val lifecycleOwner = context as? ComponentActivity
  DisposableEffect(lifecycleOwner) {
    if (lifecycleOwner == null) return@DisposableEffect onDispose {}
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) refreshKey++
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(refreshKey) {
    // Load on IO and again after the library query: on cold start the
    // database may not be ready on first composition, which made the
    // watched tick / progress bar vanish after an app restart even
    // though resume still worked from the same saved state.
    suspend fun loadPositions() {
      playbackPositions = try {
        withContext(Dispatchers.IO) {
          App.graph.playbackStateRepository.getAllPlaybackStates()
            .associate { it.mediaTitle to it.lastPosition }
        }
      } catch (_: Exception) {
        playbackPositions
      }
    }
    loadPositions()
    if (!hasMediaPermission(context)) {
      state = MediaLibraryState.NoPermission
      return@LaunchedEffect
    }
    if (state !is MediaLibraryState.Loaded) {
      state = MediaLibraryState.Loading
    }
    state = try {
      val items = withContext(Dispatchers.IO) { queryMediaLibrary(context) }
      loadPositions()
      val validUris = items.mapTo(mutableSetOf()) { it.uri.toString() }
      if (selectedUriList.any { it !in validUris }) {
        selectedUriList = selectedUriList.filter { it in validUris }
      }
      if (items.isEmpty()) MediaLibraryState.Empty else MediaLibraryState.Loaded(items)
    } catch (_: Exception) {
      MediaLibraryState.Error
    }
  }

  val loadedItems = (state as? MediaLibraryState.Loaded)?.items.orEmpty()
  LaunchedEffect(loadedItems.size) {
    if (loadedItems.isEmpty() || !MediaDetailsClient.isOnWifi(context)) return@LaunchedEffect
    withContext(Dispatchers.IO) {
      MediaDetailsClient.pruneCache(context)
      val candidates = loadedItems.take(6).filter { MediaDetailsClient.readCached(context, it.name) == null }
      for (item in candidates) {
        delay(600)
        runCatching { MediaDetailsClient.fetchDetails(context, item.name, metadataJson) }
      }
    }
  }
  val filteredItems = remember(loadedItems, query, sortBy, sortAsc, filterBy, playbackPositions) {
    val q = query.trim()
    val matched = loadedItems.filter { item ->
      val nameOk = q.isEmpty() || item.name.contains(q, ignoreCase = true)
      val watched = isWatched(item, playbackPositions)
      val progress = progressFraction(item, playbackPositions)
      val filterOk = when (filterBy) {
        HomeFilter.All -> true
        HomeFilter.Unwatched -> !watched && progress == null
        HomeFilter.InProgress -> !watched && progress != null
        HomeFilter.Watched -> watched
      }
      nameOk && filterOk
    }
    val comparator = when (sortBy) {
      HomeSort.Date -> compareBy<MediaLibraryItem> { it.dateModified }
      HomeSort.Name -> compareBy<MediaLibraryItem> { it.name.lowercase() }
      HomeSort.Size -> compareBy<MediaLibraryItem> { it.size }
      HomeSort.Duration -> compareBy<MediaLibraryItem> { it.duration ?: 0L }
    }
    if (sortAsc) matched.sortedWith(comparator) else matched.sortedWith(comparator.reversed())
  }
  val folderLevel = remember(filteredItems, currentFolder, sortBy, sortAsc, layout) {
    if (layout == HomeLayout.Folder) {
      buildFolderLevel(filteredItems, currentFolder, sortBy, sortAsc)
    } else {
      FolderLevel(emptyList(), filteredItems)
    }
  }
  val visibleItems = if (layout == HomeLayout.Folder) folderLevel.videos else filteredItems
  val selectedItems = remember(loadedItems, selectedUriList) {
    if (selectedUriList.isEmpty()) emptyList()
    else {
      val set = selectedUriList.toSet()
      loadedItems.filter { it.uri.toString() in set }
    }
  }
  val inSelectionMode = selectedItems.isNotEmpty()
  BackHandler(enabled = inSelectionMode) { selectedUriList = emptyList() }
  BackHandler(enabled = !inSelectionMode && layout == HomeLayout.Folder && currentFolder.isNotEmpty()) {
    currentFolder = currentFolder.substringBeforeLast('/', "")
  }

  // If the current folder becomes empty (e.g., all videos deleted), step up until non-empty or root.
  LaunchedEffect(layout, currentFolder, loadedItems) {
    if (layout == HomeLayout.Folder && currentFolder.isNotEmpty() && loadedItems.isNotEmpty()) {
      var candidate = currentFolder
      while (candidate.isNotEmpty()) {
        val hasAny = loadedItems.any { item ->
          val rel = relativeFolderPath(item)
          rel == candidate || rel.startsWith("$candidate/")
        }
        if (hasAny) break
        candidate = candidate.substringBeforeLast('/', "")
      }
      if (candidate != currentFolder) currentFolder = candidate
    }
  }

  fun toggleItemSelection(item: MediaLibraryItem) {
    val key = item.uri.toString()
    selectedUriList = if (key in selectedUris) {
      selectedUriList.filterNot { it == key }
    } else {
      selectedUriList + key
    }
  }

  val selectionBarState = if (inSelectionMode) {
    val visibleUris = visibleItems.map { it.uri.toString() }
    val allSelected = visibleUris.isNotEmpty() && visibleUris.all { it in selectedUris }
    val single = selectedItems.singleOrNull()
    val singleWatched = single?.let { isWatched(it, playbackPositions) } ?: false
    val singleProgress = single?.let { progressFraction(it, playbackPositions) }
    val allowAllFilesAction: (() -> Unit)? = if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()
    ) {
      {
        selectedUriList = emptyList()
        try {
          context.startActivity(
            Intent(
              android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
              Uri.parse("package:${context.packageName}"),
            ),
          )
        } catch (_: Exception) {
          toast("Open Settings > Apps > MPV UI to allow it")
        }
      }
    } else {
      null
    }
    MediaSelectionBarState(
      count = selectedItems.size,
      allSelected = allSelected,
      canRename = single != null,
      isSingleWatched = singleWatched,
      onCancel = { selectedUriList = emptyList() },
      onToggleSelectAll = {
        selectedUriList = if (allSelected) {
          emptyList()
        } else {
          (selectedUriList + visibleUris).distinct()
        }
      },
      onShare = { shareItems(selectedItems) },
      onDelete = { requestBatchDelete(selectedItems) },
      onRename = {
        single?.let {
          renameText = it.name
          renameItem = it
        }
      },
      onPlay = {
        single?.let {
          selectedUriList = emptyList()
          HomeScreen.playFile(it.uri.toString(), context)
        }
      },
      onPlayFromStart = if (single != null && (singleProgress != null || singleWatched)) {
        {
          selectedUriList = emptyList()
          setPosition(single, 1) { HomeScreen.playFile(single.uri.toString(), context) }
        }
      } else {
        null
      },
      onMarkWatched = {
        setPositionBatch(selectedItems, 0) { selectedUriList = emptyList() }
      },
      onMarkUnwatched = {
        setPositionBatch(selectedItems, null) { selectedUriList = emptyList() }
      },
      onFileInfo = {
        single?.let {
          infoItem = it
          selectedUriList = emptyList()
        }
      },
      onMoveToPrivate = if (single != null && PrivateVault.isPinSet(context)) {
        {
          moveToPrivateConfirmItem = single
          selectedUriList = emptyList()
        }
      } else {
        null
      },
      onAllowAllFiles = allowAllFilesAction,
    )
  } else {
    null
  }
  LaunchedEffect(selectionBarState) {
    onSelectionBarChange(selectionBarState)
  }
  DisposableEffect(Unit) {
    onDispose { onSelectionBarChange(null) }
  }

  Column(modifier = modifier.fillMaxSize()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(end = MaterialTheme.spacing.smaller),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(R.string.home_search_videos)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        singleLine = true,
        shape = RoundedCornerShape(50),
        modifier = Modifier
          .weight(1f)
          .padding(
            start = MaterialTheme.spacing.medium,
            top = MaterialTheme.spacing.smaller,
            bottom = MaterialTheme.spacing.smaller,
          ),
      )
      Box {
        IconButton(onClick = { showViewMenu = true }) {
          Icon(
            imageVector = when (layout) {
              HomeLayout.Grid -> Icons.Filled.ViewModule
              HomeLayout.List -> Icons.Filled.ViewList
              HomeLayout.Folder -> Icons.Filled.Folder
            },
            contentDescription = "Change view",
          )
        }
        DropdownMenu(
          expanded = showViewMenu,
          onDismissRequest = { showViewMenu = false },
        ) {
          listOf(
            Triple(HomeLayout.Grid, "Grid view", Icons.Filled.ViewModule),
            Triple(HomeLayout.List, "List view", Icons.Filled.ViewList),
            Triple(HomeLayout.Folder, "Folder view", Icons.Filled.Folder),
          ).forEach { (option, label, icon) ->
            DropdownMenuItem(
              text = { Text(label) },
              leadingIcon = { Icon(icon, contentDescription = null) },
              trailingIcon = {
                if (layout == option) Icon(Icons.Filled.Check, contentDescription = null)
              },
              onClick = {
                showViewMenu = false
                layout = option
                if (option != HomeLayout.Folder) currentFolder = ""
                homePrefs.edit().putString("layout", option.name.lowercase()).apply()
              },
            )
          }
        }
      }
      Box {
        IconButton(onClick = { showSortMenu = true }) {
          Box {
            Icon(
              imageVector = Icons.Filled.FilterList,
              contentDescription = "Sort and filter",
            )
            if (filterBy != HomeFilter.All) {
              Box(
                modifier = Modifier
                  .align(Alignment.TopEnd)
                  .size(8.dp)
                  .clip(CircleShape)
                  .background(MaterialTheme.colorScheme.primary),
              )
            }
          }
        }
        DropdownMenu(
          expanded = showSortMenu,
          onDismissRequest = { showSortMenu = false },
        ) {
          HomeSort.entries.forEach { option ->
            DropdownMenuItem(
              text = { Text(option.label) },
              trailingIcon = {
                if (sortBy == option) Icon(Icons.Filled.Check, contentDescription = null)
              },
              onClick = {
                if (sortBy == option) {
                  sortAsc = !sortAsc
                } else {
                  sortBy = option
                  sortAsc = option == HomeSort.Name
                }
                homePrefs.edit()
                  .putString("sort", sortBy.name)
                  .putBoolean("sort_asc", sortAsc)
                  .apply()
              },
            )
          }
          DropdownMenuItem(
            text = { Text(if (sortAsc) sortBy.ascLabel else sortBy.descLabel) },
            leadingIcon = { Icon(Icons.Filled.SwapVert, contentDescription = null) },
            onClick = {
              sortAsc = !sortAsc
              homePrefs.edit().putBoolean("sort_asc", sortAsc).apply()
            },
          )
          HorizontalDivider()
          HomeFilter.entries.forEach { option ->
            DropdownMenuItem(
              text = { Text(option.label) },
              trailingIcon = {
                if (filterBy == option) Icon(Icons.Filled.Check, contentDescription = null)
              },
              onClick = {
                filterBy = option
                homePrefs.edit().putString("filter", option.name).apply()
                showSortMenu = false
              },
            )
          }
        }
      }
    }
    if (layout == HomeLayout.Folder && currentFolder.isNotEmpty()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clickable { currentFolder = currentFolder.substringBeforeLast('/', "") }
          .padding(horizontal = MaterialTheme.spacing.smaller, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = { currentFolder = currentFolder.substringBeforeLast('/', "") },
          modifier = Modifier.size(36.dp),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Parent folder",
          )
        }
        Text(
          text = currentFolder.replace("/", " / "),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier
            .weight(1f)
            .padding(end = MaterialTheme.spacing.medium),
        )
      }
    }
    Box(modifier = Modifier.fillMaxSize()) {
      when (state) {
        MediaLibraryState.Loading -> CircularProgressIndicator(
          modifier = Modifier
            .align(Alignment.Center)
            .size(32.dp),
        )
        MediaLibraryState.NoPermission -> Column(
          modifier = Modifier
            .align(Alignment.Center)
            .padding(MaterialTheme.spacing.medium),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
        ) {
          Text(
            text = stringResource(R.string.home_media_permission),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
          )
          Button(onClick = { permissionLauncher.launch(requiredPermissions()) }) {
            Text(text = stringResource(R.string.home_media_allow_access))
          }
        }
        MediaLibraryState.Empty -> MediaLibraryMessage(stringResource(R.string.home_media_empty))
        MediaLibraryState.Error -> MediaLibraryMessage(stringResource(R.string.home_media_error))
        is MediaLibraryState.Loaded -> {
          if (filteredItems.isEmpty()) {
            MediaLibraryMessage(stringResource(R.string.home_media_no_results))
          } else {
            when (layout) {
              HomeLayout.Grid -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                  start = MaterialTheme.spacing.medium,
                  end = MaterialTheme.spacing.medium,
                  top = MaterialTheme.spacing.smaller,
                  bottom = 96.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
              ) {
                items(filteredItems, key = { it.uri.toString() }) { item ->
                  MediaLibraryCard(
                    item = item,
                    watched = isWatched(item, playbackPositions),
                    progress = progressFraction(item, playbackPositions),
                    selectionMode = inSelectionMode,
                    selected = item.uri.toString() in selectedUris,
                    onClick = {
                      if (inSelectionMode) toggleItemSelection(item)
                      else HomeScreen.playFile(item.uri.toString(), context)
                    },
                    onLongClick = { toggleItemSelection(item) },
                  )
                }
              }
              HomeLayout.List -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                  start = MaterialTheme.spacing.medium,
                  end = MaterialTheme.spacing.medium,
                  top = MaterialTheme.spacing.smaller,
                  bottom = 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
              ) {
                listItems(filteredItems, key = { it.uri.toString() }) { item ->
                  MediaLibraryRow(
                    item = item,
                    watched = isWatched(item, playbackPositions),
                    progress = progressFraction(item, playbackPositions),
                    selectionMode = inSelectionMode,
                    selected = item.uri.toString() in selectedUris,
                    onClick = {
                      if (inSelectionMode) toggleItemSelection(item)
                      else HomeScreen.playFile(item.uri.toString(), context)
                    },
                    onLongClick = { toggleItemSelection(item) },
                  )
                }
              }
              HomeLayout.Folder -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                  start = MaterialTheme.spacing.medium,
                  end = MaterialTheme.spacing.medium,
                  top = MaterialTheme.spacing.smaller,
                  bottom = 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
              ) {
                listItems(folderLevel.folders, key = { "folder:${it.fullPath}" }) { folder ->
                  FolderRow(
                    folder = folder,
                    onClick = { currentFolder = folder.fullPath },
                  )
                }
                listItems(folderLevel.videos, key = { it.uri.toString() }) { item ->
                  MediaLibraryRow(
                    item = item,
                    watched = isWatched(item, playbackPositions),
                    progress = progressFraction(item, playbackPositions),
                    selectionMode = inSelectionMode,
                    selected = item.uri.toString() in selectedUris,
                    onClick = {
                      if (inSelectionMode) toggleItemSelection(item)
                      else HomeScreen.playFile(item.uri.toString(), context)
                    },
                    onLongClick = { toggleItemSelection(item) },
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  infoItem?.let { item ->
    var prefetchedDetails by remember(item.name) {
      mutableStateOf(MediaDetailsClient.readCached(context, item.name))
    }
    LaunchedEffect(item.name) {
      if (prefetchedDetails == null) {
        prefetchedDetails = runCatching {
          MediaDetailsClient.fetchDetails(context, item.name, metadataJson)
        }.getOrNull()
      }
    }
    val detailsSummary = listOfNotNull(
      "Name: ${item.name}",
      (item.filePath ?: item.path)?.let { "Path: $it" },
      "Size: ${item.size.asHumanReadableByteCountBin()}",
      if (item.width > 0 && item.height > 0) {
        "Resolution: ${item.width} x ${item.height}"
      } else {
        null
      },
      item.duration?.takeIf { it > 0 }?.let { "Duration: ${formatDuration(it)}" },
      item.mimeType?.let { "Format: $it" },
    ).joinToString("\n")
    AlertDialog(
      onDismissRequest = { infoItem = null },
      title = { Text("File info") },
      text = {
        Text(
          detailsSummary,
          modifier = Modifier.verticalScroll(rememberScrollState()),
        )
      },
      confirmButton = {
        TextButton(onClick = { infoItem = null }) { Text(stringResource(R.string.generic_ok)) }
      },
      dismissButton = {
        TextButton(onClick = {
          val captured = prefetchedDetails
          val capturedName = item.name
          infoItem = null
          fullDetailsTarget = Triple(capturedName, detailsSummary, captured)
        }) { Text("Show full details") }
      },
    )
  }
  fullDetailsTarget?.let { (fileName, fileDetailsText, initialDetails) ->
    FullMediaDetailsDialog(
      fileName = fileName,
      fileDetailsText = fileDetailsText,
      initialDetails = initialDetails,
      onDismiss = { fullDetailsTarget = null },
    )
  }
  moveToPrivateConfirmItem?.let { item ->
    AlertDialog(
      onDismissRequest = { moveToPrivateConfirmItem = null },
      title = { Text("Move to private folder?") },
      text = {
        Text(
          "${item.name} will be encrypted into a single .mpvui file inside app-private storage " +
            "and removed from public storage.\n\n" +
            "Warning: uninstalling MPV UI or clearing app data permanently deletes private videos.",
        )
      },
      confirmButton = {
        TextButton(onClick = {
          val target = item
          moveToPrivateConfirmItem = null
          moveToPrivateProgress = target.name to 0
          scope.launch {
            try {
              PrivateVault.importVideo(
                context = context,
                sourceUri = target.uri,
                originalName = target.name,
                mimeType = target.mimeType ?: "video/mp4",
                expectedSize = target.size,
                durationMs = target.duration ?: 0L,
                onProgress = { pct -> moveToPrivateProgress = target.name to pct },
              )
              MediaDetailsClient.deleteCacheFor(context, target.name)
              moveToPrivateProgress = null
              toast("Moved to private folder. Removing public copy…")
              executeBatchDelete(listOf(target))
            } catch (t: Throwable) {
              moveToPrivateProgress = null
              toast("Move to private failed: ${t.message ?: t.javaClass.simpleName}")
            }
          }
        }) { Text("Move") }
      },
      dismissButton = {
        TextButton(onClick = { moveToPrivateConfirmItem = null }) {
          Text(stringResource(R.string.generic_cancel))
        }
      },
    )
  }
  moveToPrivateProgress?.let { (name, pct) ->
    AlertDialog(
      onDismissRequest = {},
      title = { Text("Encrypting video…") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
          LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
          Text("$pct%", style = MaterialTheme.typography.labelMedium)
        }
      },
      confirmButton = {},
    )
  }
  batchDeleteConfirmItems?.let { items ->
    val totalSize = items.sumOf { it.size }.asHumanReadableByteCountBin()
    val count = items.size
    AlertDialog(
      onDismissRequest = { batchDeleteConfirmItems = null },
      title = {
        Text(if (count == 1) "Permanently delete?" else "Permanently delete $count videos?")
      },
      text = {
        Text(
          if (count == 1) {
            "Permanently delete ${items.first().name} from storage? " +
              "This frees $totalSize, does not go to any recycle bin, and cannot be undone."
          } else {
            "Permanently delete $count selected videos ($totalSize total) from storage? " +
              "This does not go to any recycle bin and cannot be undone."
          },
        )
      },
      confirmButton = {
        TextButton(onClick = {
          val pending = items
          batchDeleteConfirmItems = null
          executeBatchDelete(pending)
        }) { Text("Delete") }
      },
      dismissButton = {
        TextButton(onClick = { batchDeleteConfirmItems = null }) {
          Text(stringResource(R.string.generic_cancel))
        }
      },
    )
  }
  batchDeleteReport?.let { message ->
    AlertDialog(
      onDismissRequest = { batchDeleteReport = null },
      title = { Text("Delete summary") },
      text = {
        Text(message, modifier = Modifier.verticalScroll(rememberScrollState()))
      },
      confirmButton = {
        TextButton(onClick = { batchDeleteReport = null }) {
          Text(stringResource(R.string.generic_ok))
        }
      },
    )
  }
  renameItem?.let { item ->
    AlertDialog(
      onDismissRequest = { renameItem = null },
      title = { Text("Rename") },
      text = {
        OutlinedTextField(
          value = renameText,
          onValueChange = { renameText = it },
          label = { Text("File name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      },
      confirmButton = {
        TextButton(
          enabled = renameText.isNotBlank() && renameText.trim() != item.name,
          onClick = {
            renameItem = null
            val trimmed = renameText.trim()
            if (trimmed.isNotBlank() && trimmed != item.name) {
              doRename(item, trimmed)
            }
          },
        ) { Text("Rename") }
      },
      dismissButton = {
        TextButton(onClick = { renameItem = null }) { Text(stringResource(R.string.generic_cancel)) }
      },
    )
  }
}

// Watched rule, from the player's saved playback state (keyed by file name):
// a state row exists and either playback finished (the player resets the
// saved position to 0 at the end) or at least 90% was played.
// Fraction watched (0f..1f) for the small progress bar under the title;
// null when never started or already finished (tick shows instead).
private fun progressFraction(item: MediaLibraryItem, positions: Map<String, Int>): Float? {
  val lastPosition = positions[item.name] ?: return null
  val durationMs = item.duration ?: return null
  if (lastPosition <= 0 || durationMs <= 0) return null
  val fraction = (lastPosition * 1000f / durationMs).coerceIn(0f, 1f)
  return fraction.takeIf { it > 0f && it < 0.9f }
}

private fun isWatched(item: MediaLibraryItem, positions: Map<String, Int>): Boolean {
  val lastPosition = positions[item.name] ?: return false
  if (lastPosition == 0) return true
  val durationMs = item.duration ?: return false
  return durationMs > 0 && lastPosition * 1000L >= durationMs * 9 / 10
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MenuOption(text: String, onClick: () -> Unit) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier
      .fillMaxWidth()
      .combinedClickable(onClick = onClick)
      .padding(vertical = 12.dp),
  )
}

private fun resolvedRenameName(item: MediaLibraryItem, rawNewName: String): String? {
  val cleaned = rawNewName.trim().replace("/", "_").replace("\\", "_")
  if (cleaned.isBlank()) return null
  val oldExt = item.name.substringAfterLast('.', "")
  return if (oldExt.isBlank() || cleaned.endsWith(".$oldExt", ignoreCase = true)) {
    cleaned
  } else {
    "$cleaned.$oldExt"
  }
}

/**
 * Renames the real file when its path is verified real and writable, then
 * updates MediaStore (and removes the old path from the index). Falls back
 * to a MediaStore display-name update when the path is unknown or when
 * [allowMediaStoreFallback] is true (after Android 10+/11+ consent).
 */
private fun renameFile(
  context: Context,
  item: MediaLibraryItem,
  rawNewName: String,
  allowMediaStoreFallback: Boolean = false,
): Boolean {
  val newName = resolvedRenameName(item, rawNewName) ?: return false
  val oldFile = if (item.pathIsReal) item.filePath?.let { File(it) } else null
  if (oldFile != null && oldFile.exists()) {
    val newFile = File(oldFile.parentFile, newName)
    val samePathCaseInsensitive = newFile.absolutePath.equals(oldFile.absolutePath, ignoreCase = true)
    if (newFile.exists() && !samePathCaseInsensitive) return false
    val renamed = try {
      if (samePathCaseInsensitive && newFile.absolutePath != oldFile.absolutePath) {
        val temp = File(oldFile.parentFile, ".rename_tmp_${System.nanoTime()}_${oldFile.name}")
        oldFile.renameTo(temp) && temp.renameTo(newFile)
      } else {
        oldFile.renameTo(newFile)
      }
    } catch (_: Exception) {
      false
    }
    if (renamed && newFile.exists() && (samePathCaseInsensitive || !oldFile.exists())) {
      var updated = 0
      try {
        val values = ContentValues().apply {
          put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
        }
        updated = context.contentResolver.update(item.uri, values, null, null)
      } catch (_: Exception) {
      }
      val pathsToScan = if (updated > 0 || samePathCaseInsensitive) {
        arrayOf(newFile.absolutePath)
      } else {
        arrayOf(oldFile.absolutePath, newFile.absolutePath)
      }
      android.media.MediaScannerConnection.scanFile(context, pathsToScan, null, null)
      return true
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !allowMediaStoreFallback) return false
  }
  return try {
    val id = item.uri.lastPathSegment?.toLongOrNull()
    val targetUri = if (id != null && item.uri.pathSegments.contains("file")) {
      ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    } else {
      item.uri
    }
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
    }
    if (context.contentResolver.update(targetUri, values, null, null) <= 0) {
      false
    } else {
      context.contentResolver.query(
        targetUri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null,
      )?.use { cursor ->
        cursor.moveToFirst() && cursor.getString(0) == newName
      } ?: false
    }
  } catch (_: Exception) {
    false
  }
}

// Plain thin progress bar. Material3 LinearProgressIndicator draws a
// stop-indicator dot at the end of the track, which Rahul did not want.
@Composable
private fun PlainProgressBar(progress: Float, modifier: Modifier = Modifier) {
  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(3.dp)
      .clip(RoundedCornerShape(2.dp))
      .background(MaterialTheme.colorScheme.surfaceContainerHigh),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth(progress.coerceIn(0f, 1f))
        .height(3.dp)
        .background(MaterialTheme.colorScheme.primary),
    )
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaLibraryRow(
  item: MediaLibraryItem,
  watched: Boolean,
  progress: Float?,
  selectionMode: Boolean,
  selected: Boolean,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val context = LocalContext.current
  val thumbnail by produceState<Bitmap?>(initialValue = null, item.uri) {
    value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      withContext(Dispatchers.IO) {
        try {
          context.contentResolver.loadThumbnail(item.uri, Size(512, 288), null)
        } catch (_: Exception) {
          null
        }
      }
    } else {
      null
    }
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .background(
        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
        else Color.Transparent,
      )
      .combinedClickable(onClick = onClick, onLongClick = onLongClick)
      .padding(horizontal = 4.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .width(128.dp)
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(12.dp))
        .then(
          if (selected) {
            Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
          } else {
            Modifier
          },
        )
        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
      contentAlignment = Alignment.Center,
    ) {
      val bitmap = thumbnail
      if (bitmap != null) {
        Image(
          bitmap = bitmap.asImageBitmap(),
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(
          imageVector = Icons.Filled.Movie,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(32.dp),
        )
      }
      if (watched) {
        Box(
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(4.dp)
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = stringResource(R.string.home_media_watched),
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(13.dp),
          )
        }
      }
      item.duration?.takeIf { it > 0 }?.let { duration ->
        Text(
          text = formatDuration(duration),
          color = Color.White,
          style = MaterialTheme.typography.labelSmall,
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(4.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        )
      }
    }
    Column(
      modifier = Modifier
        .weight(1f)
        .padding(start = MaterialTheme.spacing.smaller),
    ) {
      Text(
        text = item.name,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      if (progress != null) {
        PlainProgressBar(progress, modifier = Modifier.padding(top = 4.dp))
      }
      Text(
        text = metadataLine(item),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    if (selectionMode) {
      Checkbox(
        checked = selected,
        onCheckedChange = null,
        modifier = Modifier.padding(start = 8.dp),
      )
    }
  }
}

@Composable
private fun MediaLibraryMessage(text: String) {
  Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Text(
      text = text,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodyLarge,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(MaterialTheme.spacing.medium),
    )
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaLibraryCard(
  item: MediaLibraryItem,
  watched: Boolean,
  progress: Float?,
  selectionMode: Boolean,
  selected: Boolean,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val context = LocalContext.current
  val thumbnail by produceState<Bitmap?>(initialValue = null, item.uri) {
    value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      withContext(Dispatchers.IO) {
        try {
          context.contentResolver.loadThumbnail(item.uri, Size(512, 288), null)
        } catch (_: Exception) {
          null
        }
      }
    } else {
      null
    }
  }
  Column(
    modifier = Modifier
      .clip(RoundedCornerShape(12.dp))
      .background(
        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        else Color.Transparent,
      )
      .combinedClickable(onClick = onClick, onLongClick = onLongClick)
      .padding(if (selected) 2.dp else 0.dp),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(12.dp))
        .then(
          if (selected) {
            Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
          } else {
            Modifier
          },
        )
        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
      contentAlignment = Alignment.Center,
    ) {
      val bitmap = thumbnail
      if (bitmap != null) {
        Image(
          bitmap = bitmap.asImageBitmap(),
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(
          imageVector = Icons.Filled.Movie,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(40.dp),
        )
      }
      if (watched) {
        // Tick badge in mpvKt's own accent colour.
        Box(
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(6.dp)
            .size(24.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = stringResource(R.string.home_media_watched),
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(16.dp),
          )
        }
      }
      if (selectionMode) {
        Box(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(24.dp)
            .clip(CircleShape)
            .background(
              if (selected) MaterialTheme.colorScheme.primary
              else Color.Black.copy(alpha = 0.45f),
            )
            .border(
              width = 1.5.dp,
              color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
              shape = CircleShape,
            ),
          contentAlignment = Alignment.Center,
        ) {
          if (selected) {
            Icon(
              imageVector = Icons.Filled.Check,
              contentDescription = "Selected",
              tint = MaterialTheme.colorScheme.onPrimary,
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }
      item.duration?.takeIf { it > 0 }?.let { duration ->
        Text(
          text = formatDuration(duration),
          color = Color.White,
          style = MaterialTheme.typography.labelSmall,
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(6.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        )
      }
    }
    Text(
      text = item.name,
      color = MaterialTheme.colorScheme.onSurface,
      style = MaterialTheme.typography.bodyMedium,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(top = 6.dp),
    )
    if (progress != null) {
      PlainProgressBar(progress, modifier = Modifier.padding(top = 4.dp))
    }
    Text(
      text = metadataLine(item),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodySmall,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun metadataLine(item: MediaLibraryItem): String {
  val size = item.size.asHumanReadableByteCountBin()
  val resolution = if (item.width > 0 && item.height > 0) {
    "${min(item.width, item.height)}p"
  } else {
    null
  }
  return if (resolution != null) "$resolution · $size" else size
}

private fun formatDuration(durationMs: Long): String {
  val totalSeconds = durationMs / 1000
  val hours = totalSeconds / 3600
  val minutes = (totalSeconds % 3600) / 60
  val seconds = totalSeconds % 60
  return if (hours > 0) {
    String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
  } else {
    String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
  }
}

internal fun queryMediaLibrary(context: Context): List<MediaLibraryItem> {
  // Video files only, all types MediaStore knows. The Files collection also
  // catches video mime types that never made it into the Video collection;
  // de-duplicate by real path (or MediaStore id) so the same file does not
  // show twice, while a second copy with the same name+size still shows.
  val items = queryCollection(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).toMutableList()
  fun keyOf(item: MediaLibraryItem) =
    item.filePath ?: item.uri.lastPathSegment?.let { "id:$it" } ?: item.uri.toString()
  val seen = items.mapTo(mutableSetOf()) { keyOf(it) }
  val extra = try {
    queryCollection(
      context,
      MediaStore.Files.getContentUri("external"),
      selection = "${MediaStore.MediaColumns.MIME_TYPE} LIKE ?",
      selectionArgs = arrayOf("video/%"),
    )
  } catch (_: Exception) {
    emptyList()
  }
  items += extra.filter { seen.add(keyOf(it)) }
  return items.sortedByDescending { it.dateModified }
}

private fun queryCollection(
  context: Context,
  collection: Uri,
  selection: String? = null,
  selectionArgs: Array<String>? = null,
): List<MediaLibraryItem> {
  val projection = mutableListOf(
    MediaStore.MediaColumns._ID,
    MediaStore.MediaColumns.DISPLAY_NAME,
    MediaStore.MediaColumns.SIZE,
    MediaStore.MediaColumns.DATE_MODIFIED,
  )
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    projection += MediaStore.MediaColumns.DURATION
  }
  projection += MediaStore.Video.Media.WIDTH
  projection += MediaStore.Video.Media.HEIGHT
  projection += MediaStore.MediaColumns.MIME_TYPE
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    projection += MediaStore.MediaColumns.RELATIVE_PATH
  }
  // Real path + owner: delete/rename act on the file itself and know
  // whether Android will ask for consent. DATA is deprecated but still
  // returned for media; RELATIVE_PATH is the fallback below.
  projection += MediaStore.MediaColumns.DATA
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    projection += MediaStore.MediaColumns.OWNER_PACKAGE_NAME
  }
  val items = mutableListOf<MediaLibraryItem>()
  context.contentResolver.query(
    collection,
    projection.toTypedArray(),
    selection,
    selectionArgs,
    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
  )?.use { cursor ->
    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
    val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
    val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
    val durationColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
    val widthColumn = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
    val heightColumn = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
    val mimeColumn = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
    val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
    } else {
      -1
    }
    val dataColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
    val ownerColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      cursor.getColumnIndex(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
    } else {
      -1
    }
    while (cursor.moveToNext()) {
      val name = cursor.getString(nameColumn) ?: continue
      items += MediaLibraryItem(
        uri = ContentUris.withAppendedId(collection, cursor.getLong(idColumn)),
        name = name,
        size = cursor.getLong(sizeColumn),
        dateModified = cursor.getLong(dateColumn),
        duration = if (durationColumn >= 0 && !cursor.isNull(durationColumn)) {
          cursor.getLong(durationColumn)
        } else {
          null
        },
        isVideo = true,
        width = if (widthColumn >= 0 && !cursor.isNull(widthColumn)) cursor.getInt(widthColumn) else 0,
        height = if (heightColumn >= 0 && !cursor.isNull(heightColumn)) cursor.getInt(heightColumn) else 0,
        mimeType = if (mimeColumn >= 0) cursor.getString(mimeColumn) else null,
        path = if (pathColumn >= 0) cursor.getString(pathColumn) else null,
        filePath = run {
          val data = if (dataColumn >= 0 && !cursor.isNull(dataColumn)) {
            cursor.getString(dataColumn)?.takeIf { it.isNotBlank() }
          } else {
            null
          }
          val relative = if (pathColumn >= 0) cursor.getString(pathColumn) else null
          data ?: relative?.takeIf { it.isNotBlank() }?.let {
            // Primary volume only; SD-card files keep their DATA path above.
            File(
              Environment.getExternalStorageDirectory(),
              it.trim('/') + "/" + name,
            ).absolutePath
          }
        },
        pathIsReal = dataColumn >= 0 && !cursor.isNull(dataColumn) &&
          !cursor.getString(dataColumn).isNullOrBlank(),
        ownerPackage = if (ownerColumn >= 0 && !cursor.isNull(ownerColumn)) {
          cursor.getString(ownerColumn)
        } else {
          null
        },
      )
    }
  }
  return items
}

private fun Long.asHumanReadableByteCountBin(): String {
  val absB = if (this == Long.MIN_VALUE) Long.MAX_VALUE else abs(this)
  if (absB < 1024) return "$this B"
  var value = absB
  val units = StringCharacterIterator("KMGTPE")
  var i = 40
  while (i >= 0 && absB > 0xfffccccccccccccL shr i) {
    value = value shr 10
    units.next()
    i -= 10
  }
  value *= signum(this)
  return String.format(
    locale = java.util.Locale.US,
    format = "%.1f %ciB",
    value / 1024.0,
    units.current(),
  )
}

private data class FolderLevel(
  val folders: List<FolderEntry>,
  val videos: List<MediaLibraryItem>,
)

/**
 * Normalizes a video's parent directory relative to primary external storage
 * (e.g. "/storage/emulated/0/Movies/Torrent/a.mp4" -> "Movies/Torrent").
 */
private fun relativeFolderPath(item: MediaLibraryItem): String {
  val root = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
  val raw = item.filePath?.let { path ->
    val parent = path.substringBeforeLast('/', "")
    when {
      parent == root -> ""
      parent.startsWith("$root/") -> parent.removePrefix("$root/")
      parent.startsWith("/storage/emulated/0/") -> parent.removePrefix("/storage/emulated/0/")
      parent == "/storage/emulated/0" -> ""
      else -> parent.trim('/')
    }
  } ?: item.path.orEmpty().trim('/')
  return raw.replace('\\', '/').trim('/')
}

/**
 * Builds one level of the nested folder tree from already-filtered & sorted [items].
 * Only non-empty folders (containing matching videos directly or in subfolders) are returned.
 */
private fun buildFolderLevel(
  items: List<MediaLibraryItem>,
  currentFolder: String,
  sortBy: HomeSort,
  sortAsc: Boolean,
): FolderLevel {
  val prefix = if (currentFolder.isEmpty()) "" else "$currentFolder/"
  val directVideos = mutableListOf<MediaLibraryItem>()
  val childAgg = linkedMapOf<String, MutableList<MediaLibraryItem>>()

  for (item in items) {
    val rel = relativeFolderPath(item)
    when {
      rel == currentFolder -> directVideos += item
      prefix.isEmpty() && rel.isNotEmpty() -> {
        val nextSegment = rel.substringBefore('/')
        childAgg.getOrPut(nextSegment) { mutableListOf() } += item
      }
      prefix.isNotEmpty() && rel.startsWith(prefix) -> {
        val remainder = rel.removePrefix(prefix)
        val nextSegment = remainder.substringBefore('/')
        if (nextSegment.isNotEmpty()) {
          val fullChild = "$currentFolder/$nextSegment"
          childAgg.getOrPut(fullChild) { mutableListOf() } += item
        }
      }
    }
  }

  val folders = childAgg.map { (fullPath, nestedItems) ->
    FolderEntry(
      name = fullPath.substringAfterLast('/'),
      fullPath = fullPath,
      videoCount = nestedItems.size,
      totalSize = nestedItems.sumOf { it.size },
      latestModified = nestedItems.maxOfOrNull { it.dateModified } ?: 0L,
      maxDuration = nestedItems.maxOfOrNull { it.duration ?: 0L } ?: 0L,
    )
  }
  val comparator = when (sortBy) {
    HomeSort.Date -> compareBy<FolderEntry> { it.latestModified }
    HomeSort.Name -> compareBy<FolderEntry> { it.name.lowercase() }
    HomeSort.Size -> compareBy<FolderEntry> { it.totalSize }
    HomeSort.Duration -> compareBy<FolderEntry> { it.maxDuration }
  }
  val sortedFolders = if (sortAsc) folders.sortedWith(comparator) else folders.sortedWith(comparator.reversed())
  return FolderLevel(folders = sortedFolders, videos = directVideos)
}

@Composable
private fun FolderRow(
  folder: FolderEntry,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onClick)
      .padding(vertical = 6.dp, horizontal = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .width(88.dp)
        .height(54.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Filled.Folder,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(32.dp),
      )
    }
    Column(
      modifier = Modifier
        .weight(1f)
        .padding(start = MaterialTheme.spacing.smaller),
    ) {
      Text(
        text = folder.name,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = if (folder.videoCount == 1) "1 video" else "${folder.videoCount} videos",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Icon(
      imageVector = Icons.Filled.ChevronRight,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
