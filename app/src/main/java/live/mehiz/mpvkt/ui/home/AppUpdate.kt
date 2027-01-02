package live.mehiz.mpvkt.ui.home

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.BuildConfig
import org.json.JSONObject

internal data class AppRelease(
  val version: String,
  val notes: String,
  val apkUrl: String,
  val apkName: String,
  val apkSize: Long = 0L,
  val publishedAt: String = "",
)

internal data class ParsedReleaseNotes(
  val whatsNew: List<String>,
  val bugFixes: List<String>,
)

private const val UPDATE_PREFS = "updates"
private const val KEY_DISMISSED_VERSION = "dismissed_version"

@Volatile
private var checkedThisProcess = false

private fun versionParts(v: String): List<Int> =
  v.trim().removePrefix("v").substringBefore("-").split(".")
    .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

internal fun isNewerVersion(candidate: String, current: String): Boolean {
  val a = versionParts(candidate)
  val b = versionParts(current)
  for (i in 0 until maxOf(a.size, b.size)) {
    val x = a.getOrElse(i) { 0 }
    val y = b.getOrElse(i) { 0 }
    if (x != y) return x > y
  }
  return false
}

/**
 * Checks Rahul482694/mpvKt-Plus GitHub releases for a newer version.
 * "Later" persists dismissal per version so the same release never nags again
 * on subsequent launches (while manual Check for updates always shows it).
 */
internal suspend fun checkForAppUpdate(
  context: Context,
  force: Boolean = false,
): AppRelease? = withContext(Dispatchers.IO) {
  if (!force && checkedThisProcess) return@withContext null
  var conn: HttpURLConnection? = null
  try {
    conn = URL(
      "https://api.github.com/repos/Rahul482694/mpvKt-Plus/releases/latest",
    ).openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 15_000
    conn.setRequestProperty("Accept", "application/vnd.github+json")
    conn.setRequestProperty("User-Agent", "MPV-UI/${BuildConfig.VERSION_NAME}")
    if (conn.responseCode != 200) {
      runCatching { conn.errorStream?.close() }
      return@withContext null
    }
    val body = conn.inputStream.bufferedReader().use { it.readText() }
    checkedThisProcess = true
    val json = JSONObject(body)
    val version = json.optString("tag_name").removePrefix("v")
    if (version.isBlank() || !isNewerVersion(version, BuildConfig.VERSION_NAME)) {
      return@withContext null
    }
    val dismissed = context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
      .getString(KEY_DISMISSED_VERSION, null)
    if (!force && dismissed == version) {
      return@withContext null
    }
    val abi = Build.SUPPORTED_ABIS.firstOrNull {
      it == "arm64-v8a" || it == "armeabi-v7a"
    } ?: "arm64-v8a"
    val assets = json.optJSONArray("assets") ?: return@withContext null
    var apkUrl: String? = null
    var apkName: String? = null
    var apkSize = 0L
    for (i in 0 until assets.length()) {
      val asset = assets.getJSONObject(i)
      val name = File(asset.optString("name")).name
      if (name.endsWith(".apk") && name.contains(abi) && !name.contains("debug")) {
        apkUrl = asset.optString("browser_download_url")
        apkName = name
        apkSize = asset.optLong("size")
        break
      }
    }
    if (apkUrl.isNullOrBlank() || apkName.isNullOrBlank()) return@withContext null
    AppRelease(
      version = version,
      notes = json.optString("body").trim(),
      apkUrl = apkUrl,
      apkName = apkName,
      apkSize = apkSize,
      publishedAt = formatReleaseDate(json.optString("published_at")),
    )
  } catch (ce: CancellationException) {
    throw ce
  } catch (t: Throwable) {
    Log.w("mpvKt", "update check failed", t)
    null
  } finally {
    conn?.disconnect()
  }
}

internal fun dismissAppUpdate(context: Context, version: String) {
  context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
    .edit()
    .putString(KEY_DISMISSED_VERSION, version)
    .apply()
}

private fun formatReleaseDate(iso: String): String {
  if (iso.isBlank()) return ""
  return runCatching {
    val datePart = iso.substringBefore("T")
    val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(datePart)
    if (parsed != null) SimpleDateFormat("MMM d, yyyy", Locale.US).format(parsed) else datePart
  }.getOrDefault(iso.substringBefore("T"))
}

private fun formatSizeMb(bytes: Long): String {
  if (bytes <= 0L) return ""
  return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/**
 * Strips developer clutter (tables, SHA-256 hashes, package ids, commit hashes,
 * minSdk/launcher lines) and extracts clean What's New and Bug Fixes bullets.
 */
internal fun parseReleaseNotes(raw: String): ParsedReleaseNotes {
  val whatsNew = mutableListOf<String>()
  val bugFixes = mutableListOf<String>()
  var section = "new"

  val noisePatterns = listOf(
    "sha256", "sha-256", "file |", "| ---", "built from", "release package",
    "launcher label", "minsdk", "signed build of", "io.github.", "versioncode",
    "arm64-v8a", "armeabi-v7a",
  )

  for (rawLine in raw.lines()) {
    val trimmed = rawLine.trim()
    if (trimmed.isEmpty()) continue
    // Stop cleanly at the GitHub developer-details separator line.
    if (trimmed == "---" || trimmed == "***") break
    // Never show markdown tables or pipe-separated rows.
    if (trimmed.startsWith("|") || trimmed.endsWith("|")) continue

    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("#")) {
      when {
        lower.contains("bug") || lower.contains("fix") -> section = "fix"
        lower.contains("what's new") || lower.contains("whats new") || lower.contains("feature") || lower.contains("new") -> section = "new"
        lower.contains("detail") || lower.contains("hash") || lower.contains("checksum") -> break
      }
      continue
    }
    if (noisePatterns.any { lower.contains(it) }) continue
    // Drop standalone hex hashes.
    if (Regex("^[0-9a-f]{32,}$", RegexOption.IGNORE_CASE).matches(trimmed.replace("`", ""))) continue

    val cleaned = trimmed
      .removePrefix("- ")
      .removePrefix("* ")
      .removePrefix("• ")
      .replace("`", "")
      .trim()
    if (cleaned.length < 3) continue
    val isFix = section == "fix" ||
      cleaned.lowercase(Locale.ROOT).startsWith("fixed ") ||
      cleaned.lowercase(Locale.ROOT).startsWith("**fixed")
    if (isFix) bugFixes += cleaned else whatsNew += cleaned
  }
  return ParsedReleaseNotes(whatsNew = whatsNew, bugFixes = bugFixes)
}

/** Renders inline `**bold**` spans cleanly without ever showing raw `**` stars. */
private fun renderBoldMarkdown(text: String): AnnotatedString = buildAnnotatedString {
  var i = 0
  while (i < text.length) {
    val start = text.indexOf("**", i)
    if (start < 0) {
      append(text.substring(i).replace("*", ""))
      break
    }
    append(text.substring(i, start).replace("*", ""))
    val end = text.indexOf("**", start + 2)
    if (end < 0) {
      append(text.substring(start + 2).replace("*", ""))
      break
    }
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
      append(text.substring(start + 2, end))
    }
    i = end + 2
  }
}

private suspend fun downloadApk(
  context: Context,
  release: AppRelease,
  onProgress: (Int) -> Unit,
): File = withContext(Dispatchers.IO) {
  val dir = File(context.cacheDir, "updates").apply { mkdirs() }
  val safeName = File(release.apkName).name
  val file = File(dir, safeName)
  val temp = File(dir, "$safeName.part")
  if (file.exists() && file.length() > 0 &&
    release.apkSize > 0 && file.length() == release.apkSize
  ) {
    onProgress(100)
    return@withContext file
  }
  temp.delete()
  var conn: HttpURLConnection? = null
  try {
    conn = URL(release.apkUrl).openConnection() as HttpURLConnection
    conn.connectTimeout = 20_000
    conn.readTimeout = 30_000
    conn.instanceFollowRedirects = true
    conn.setRequestProperty("User-Agent", "MPV-UI/${BuildConfig.VERSION_NAME}")
    if (conn.responseCode != HttpURLConnection.HTTP_OK) {
      runCatching { conn.errorStream?.close() }
      error("server returned ${conn.responseCode}")
    }
    val total = conn.contentLengthLong
    conn.inputStream.use { input ->
      temp.outputStream().use { output ->
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          output.write(buffer, 0, read)
          done += read
          if (total > 0) onProgress((done * 100 / total).toInt())
        }
      }
    }
    val expected = if (release.apkSize > 0) release.apkSize else total
    val actual = temp.length()
    if (expected > 0 && actual != expected) {
      temp.delete()
      error("download incomplete, please retry")
    }
    file.delete()
    if (!temp.renameTo(file)) {
      temp.copyTo(file, overwrite = true)
      temp.delete()
    }
    file
  } catch (t: Throwable) {
    temp.delete()
    throw t
  } finally {
    conn?.disconnect()
  }
}

private fun launchInstaller(context: Context, file: File): String? {
  return try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      context.startActivity(
        Intent(
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
          Uri.parse("package:${context.packageName}"),
        ),
      )
      return "Allow installing apps from MPV UI, then tap Install again."
    }
    val uri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.provider",
      file,
    )
    context.startActivity(
      Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      },
    )
    null
  } catch (e: Exception) {
    "Could not open installer: ${e.message ?: e.javaClass.simpleName}"
  }
}

/** Sample release used by Developer options → Preview update dialog. */
internal fun samplePreviewRelease(): AppRelease = AppRelease(
  version = BuildConfig.VERSION_NAME,
  notes = """
    ## What's New
    - **Extra format support**: Optional downloadable font, shader, and extractor packs.
    - **In-app downloader**: Download videos, audio-only, and subtitles with pause/resume.
    - **Hidden private folder**: 4-digit PIN vault with on-the-fly AES `.mpvui` encryption.

    ## Bug Fixes
    - **Fixed ambient glow flicker**: Steady edge-sampled lighting with stats overlay ON.
    - **Clean update dialog**: Removed raw tables, hashes, and markdown symbols.
  """.trimIndent(),
  apkUrl = "",
  apkName = "MPV-UI-v${BuildConfig.VERSION_NAME}-arm64-v8a.apk",
  apkSize = 48_000_000L,
  publishedAt = "Jan 2, 2027",
)

@Composable
internal fun AppUpdateDialog(release: AppRelease, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var downloading by remember { mutableStateOf(false) }
  var progress by remember { mutableStateOf(0) }
  var error by remember { mutableStateOf<String?>(null) }
  val parsed = remember(release.notes) { parseReleaseNotes(release.notes) }

  AlertDialog(
    onDismissRequest = { if (!downloading) onDismiss() },
    title = {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = "Update available — v${release.version}",
          style = MaterialTheme.typography.headlineSmall,
          fontWeight = FontWeight.Bold,
        )
      }
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 360.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (parsed.whatsNew.isNotEmpty()) {
          Text(
            text = "What's New",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
          )
          Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            parsed.whatsNew.forEach { bullet ->
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(
                  text = renderBoldMarkdown(bullet),
                  style = MaterialTheme.typography.bodyMedium,
                )
              }
            }
          }
        }
        if (parsed.bugFixes.isNotEmpty()) {
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = "Bug Fixes",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
          )
          Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            parsed.bugFixes.forEach { bullet ->
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(
                  text = renderBoldMarkdown(bullet),
                  style = MaterialTheme.typography.bodyMedium,
                )
              }
            }
          }
        }
        if (parsed.whatsNew.isEmpty() && parsed.bugFixes.isEmpty()) {
          Text(
            text = "A new version of MPV UI is ready with performance improvements and bug fixes.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
        val meta = listOfNotNull(
          "Current: v${BuildConfig.VERSION_NAME}",
          formatSizeMb(release.apkSize).takeIf { it.isNotBlank() }?.let { "Size: $it" },
          release.publishedAt.takeIf { it.isNotBlank() },
        ).joinToString("  ·  ")
        Text(
          text = meta,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (downloading) {
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Downloading update… $progress%",
              style = MaterialTheme.typography.labelMedium,
            )
            LinearProgressIndicator(
              progress = { progress / 100f },
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
        error?.let { msg ->
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.errorContainer,
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        enabled = !downloading && release.apkUrl.isNotBlank(),
        onClick = {
          downloading = true
          error = null
          scope.launch {
            try {
              val file = downloadApk(context, release) { progress = it }
              error = launchInstaller(context, file)
              if (error == null) onDismiss()
            } catch (ce: CancellationException) {
              throw ce
            } catch (t: Throwable) {
              error = "Download failed: ${t.message ?: "connection error"}"
            } finally {
              downloading = false
            }
          }
        },
      ) { Text(if (error != null) "Retry" else "Install") }
    },
    dismissButton = {
      TextButton(
        enabled = !downloading,
        onClick = {
          dismissAppUpdate(context, release.version)
          onDismiss()
        },
      ) { Text("Later") }
    },
  )
}
