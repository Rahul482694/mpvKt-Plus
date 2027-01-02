package live.mehiz.mpvkt.subs

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.preferences.SubtitlesPreferences
import live.mehiz.mpvkt.ui.player.manager.TracksState
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Downloads subtitles from Wyzie Subs and hands them to mpv.
 *
 * The file is saved beside the video itself, in the same folder (internal storage, SD card,
 * a download-manager folder like 1DM), named `<video>.<lang>.<format>` so it is visible next
 * to the video and found again on relaunch. Only when that folder cannot be resolved or is
 * not writable does it fall back to the app-private files/subtitles folder, and the caller
 * tells the user the actual location either way. The video -> subtitle mapping is remembered
 * so reopening the same video after closing the app loads the subtitle again automatically.
 */
class WyzieSubtitles(
  private val context: Context,
  private val preferences: SubtitlesPreferences,
  private val tracks: TracksState,
  json: Json,
) {
  private val client = WyzieClient(json)

  /** The video currently playing; set by the playback service on every play(). */
  @Volatile var currentVideoUri: Uri? = null

  // subtitle paths already handed to mpv for the current video, so auto-load never duplicates
  private val loadedPaths = java.util.Collections.synchronizedSet(mutableSetOf<String>())

  fun onNewVideo(uri: Uri?) {
    currentVideoUri = uri
    loadedPaths.clear()
  }

  val keyConfigured: Boolean
    get() = preferences.wyzieKey.get().isNotBlank()

  fun keyPreference() = preferences.wyzieKey

  fun currentKey(): String = preferences.wyzieKey.get()

  fun saveKey(key: String) {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) {
      preferences.wyzieKey.delete()
    } else {
      preferences.wyzieKey.set(trimmed)
    }
  }

  fun suggestedQuery(mediaTitle: String): String = SubtitleNameParser.searchQueryFrom(mediaTitle)

  fun seasonEpisode(mediaTitle: String): Pair<Int, Int>? = SubtitleNameParser.seasonEpisode(mediaTitle)

  suspend fun searchTitles(query: String): List<TitleHit> = client.searchTitles(query)

  suspend fun searchSubtitles(
    hit: TitleHit,
    season: Int?,
    episode: Int?,
    mediaTitle: String,
  ): List<WyzieSub> {
    val key = preferences.wyzieKey.get().trim()
    if (key.isBlank()) throw SubtitleException("Add your free Wyzie key first.")
    return client.search(
      imdbId = hit.imdbId,
      season = season,
      episode = episode,
      languages = languages(),
      fileName = mediaTitle.substringAfterLast('/').substringAfterLast('\\'),
      key = key,
    )
  }

  /** Where a downloaded subtitle actually landed; [besideVideo] is false on fallback. */
  data class SavedSubtitle(val file: File, val besideVideo: Boolean)

  private fun writeAtomic(target: File, bytes: ByteArray) {
    val parent = target.parentFile ?: error("No parent directory for ${target.absolutePath}")
    val temp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
    try {
      temp.writeBytes(bytes)
      if (!temp.renameTo(target)) {
        temp.copyTo(target, overwrite = true)
        temp.delete()
      }
    } catch (e: Exception) {
      temp.delete()
      throw e
    }
  }

  suspend fun downloadAndLoad(sub: WyzieSub, mediaTitle: String): SavedSubtitle =
    withContext(Dispatchers.IO) {
      val videoUri = currentVideoUri
      val rawBytes = client.download(sub)
      val format = sub.format.lowercase().replace(Regex("[^a-z0-9]"), "")
      val isBinary = format in BINARY_FORMATS ||
        (rawBytes.size >= 2 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) ||
        (rawBytes.size >= 2 && rawBytes[0] == 0x1F.toByte() && rawBytes[1] == 0x8B.toByte())
      val payload = if (isBinary) rawBytes else rawBytes.toUtf8Text().toByteArray(Charsets.UTF_8)
      val videoFile = resolveVideoFile(videoUri)
      val stillSameVideo = videoUri == currentVideoUri
      if (videoFile != null) {
        val beside = File(videoFile.parentFile, besideVideoName(sub, videoFile.name))
        try {
          writeAtomic(beside, payload)
          // make it visible to file managers / MediaStore straight away
          MediaScannerConnection.scanFile(context, arrayOf(beside.absolutePath), null, null)
          remember(videoUri, beside)
          if (stillSameVideo) loadOnce(beside)
          Log.i(TAG, "subtitle saved beside video: ${beside.absolutePath}")
          return@withContext SavedSubtitle(beside, besideVideo = true)
        } catch (e: Exception) {
          // unwritable folder (scoped storage, read-only SD, no all-files access):
          // fall through to the app folder and let the caller say so, never claim beside-video
          Log.w(TAG, "beside-video write failed (${beside.absolutePath}): ${e.message}")
        }
      } else {
        Log.w(TAG, "could not resolve video folder for $videoUri; using app folder")
      }
      val directory = File(context.filesDir, SUBTITLE_DIRECTORY).apply { mkdirs() }
      val file = File(directory, fileNameFor(sub, mediaTitle))
      writeAtomic(file, payload)
      remember(videoUri, file)
      if (stillSameVideo) loadOnce(file)
      SavedSubtitle(file, besideVideo = false)
    }

  /**
   * Reopen path: load the subtitle remembered for this video, else scan the video's own
   * folder for `<video>.*.<subtitle ext>`. Called after the file loads; no-op for streams.
   */
  fun autoLoadForCurrentVideo(selectIfLoaded: Boolean = true) {
    val videoUri = currentVideoUri
    val remembered = recall(videoUri)?.takeIf { it.isFile }
    if (remembered != null) {
      if (videoUri == currentVideoUri) loadOnce(remembered, selectIfLoaded)
      return
    }
    val videoFile = resolveVideoFile(videoUri) ?: return
    val base = videoFile.name.substringBeforeLast('.')
    if (base.isBlank()) return
    val match = videoFile.parentFile?.listFiles()
      ?.filter {
        it.isFile && it.name.startsWith("$base.") &&
          it.extension.lowercase() in SUBTITLE_EXTENSIONS
      }
      ?.sortedBy { it.name }
      ?.firstOrNull()
    if (match != null) {
      remember(videoUri, match)
      if (videoUri == currentVideoUri) loadOnce(match, selectIfLoaded)
    }
  }

  private fun loadOnce(file: File, select: Boolean = true) {
    if (loadedPaths.add(file.absolutePath)) tracks.addSubtitleFile(file.absolutePath, select)
  }

  private fun remember(uri: Uri?, file: File) {
    val key = uri?.toString() ?: return
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putString(key, file.absolutePath).apply()
  }

  private fun recall(uri: Uri?): File? {
    val key = uri?.toString() ?: return null
    val path = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
    return path?.let { File(it) }
  }

  /**
   * The real file behind the playing video, or null when it cannot be trusted.
   * file:// is taken as-is. content:// is resolved through MediaStore: DATA is the real
   * path (covers SD card and secondary volumes) and is only trusted when that file exists.
   * Without DATA, RELATIVE_PATH is joined onto the correct volume root (primary vs the
   * named secondary volume) and likewise only trusted when the video file exists there —
   * a fabricated primary-storage path for an SD file is never returned.
   */
  private fun resolveVideoFile(targetUri: Uri? = currentVideoUri): File? {
    val uri = targetUri ?: return null
    when (uri.scheme) {
      "file" -> return uri.path?.let { File(it) }?.takeIf { it.isFile && it.parentFile?.isDirectory == true }
      "content" -> Unit
      else -> return null // http(s) stream: no folder beside it
    }
    val projection = mutableListOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      projection += MediaStore.MediaColumns.RELATIVE_PATH
      projection += MediaStore.MediaColumns.VOLUME_NAME
    }
    return try {
      context.contentResolver.query(uri, projection.toTypedArray(), null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        fun col(name: String): String? =
          c.getColumnIndex(name).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) }
        val displayName = col(MediaStore.MediaColumns.DISPLAY_NAME)
        val data = col(MediaStore.MediaColumns.DATA)?.takeIf { it.isNotBlank() }
        if (data != null) {
          val file = File(data)
          if (file.isFile && file.parentFile?.isDirectory == true) return@use file
          Log.w(TAG, "DATA path not on disk, ignoring: $data")
        }
        val relative = col(MediaStore.MediaColumns.RELATIVE_PATH)?.trim('/')
        val volume = col(MediaStore.MediaColumns.VOLUME_NAME)
        if (relative != null && displayName != null) {
          val root = volumeRoot(volume) ?: return@use null
          val file = File(File(root, relative), displayName)
          if (file.isFile && file.parentFile?.isDirectory == true) return@use file
          Log.w(TAG, "RELATIVE_PATH candidate not on disk, ignoring: ${file.absolutePath}")
        }
        null
      }
    } catch (e: Exception) {
      Log.w(TAG, "video folder resolution failed: ${e.message}")
      null
    }
  }

  /** Root directory of a MediaStore volume: primary, or the matching secondary (SD) volume. */
  private fun volumeRoot(volumeName: String?): File? {
    if (volumeName.isNullOrBlank() ||
      volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY ||
      volumeName == MediaStore.VOLUME_EXTERNAL
    ) {
      return Environment.getExternalStorageDirectory()
    }
    // App-specific dirs exist on every mounted volume: <root>/Android/data/<pkg>/files
    for (dir in context.getExternalFilesDirs(null)) {
      val root = dir?.absolutePath?.substringBefore("/Android/data/")?.let { File(it) } ?: continue
      if (root.name.equals(volumeName, ignoreCase = true)) return root
    }
    Log.w(TAG, "no mounted volume matches '$volumeName'")
    return null
  }

  private fun besideVideoName(sub: WyzieSub, videoName: String): String {
    val base = videoName.substringBeforeLast('.').ifBlank { "subtitle" }
    val language = sub.language.replace(Regex("[^A-Za-z-]"), "").ifBlank { "und" }
    val format = sub.format.ifBlank { "srt" }.lowercase()
      .replace(Regex("[^a-z0-9]"), "").ifBlank { "srt" }
    return "$base.$language.$format"
  }

  private fun languages(): String {
    val preferred = preferences.preferredLanguages.get()
      .split(',')
      .map { it.trim() }
      .filter { it.isNotBlank() }
    return preferred.joinToString(",").ifBlank { "en" }
  }

  private fun fileNameFor(sub: WyzieSub, mediaTitle: String): String {
    val base = SubtitleNameParser.searchQueryFrom(mediaTitle)
      .ifBlank { "subtitle" }
      .replace(Regex("""[^A-Za-z0-9 ]"""), "")
      .trim()
      .replace(' ', '_')
      .ifBlank { "subtitle" }
    val language = sub.language.replace(Regex("""[^A-Za-z-]"""), "").ifBlank { "und" }
    val id = sub.id.ifBlank { sub.url.hashCode().toString() }
      .replace(Regex("""[^A-Za-z0-9]"""), "")
      .take(24)
    val format = sub.format.ifBlank { "srt" }.lowercase()
      .replace(Regex("""[^a-z0-9]"""), "")
      .ifBlank { "srt" }
    return "$base-$language-$id.$format"
  }

  companion object {
    private const val TAG = "WyzieSubtitles"
    private const val SUBTITLE_DIRECTORY = "subtitles"
    private const val PREFS = "wyzie_subtitle_map"
    private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub")
    private val BINARY_FORMATS = setOf("sup", "pgs", "idx", "zip", "gz")
  }
}

/** Decodes subtitle bytes as UTF-8, falling back to Windows-1252 for old files. */
fun ByteArray.toUtf8Text(): String {
  val decoder = Charsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT)
  return try {
    decoder.decode(ByteBuffer.wrap(this)).toString().removePrefix("\uFEFF")
  } catch (e: CharacterCodingException) {
    String(this, Charset.forName("windows-1252"))
  }
}
