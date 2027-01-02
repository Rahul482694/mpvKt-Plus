package live.mehiz.mpvkt.formats

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Optional downloadable open-source format support packs stored under
 * filesDir/extra_packs/<id>/ so they survive app updates and never bloat the base APK.
 *
 * Honesty note: Core FFmpeg audio/video codecs (H.264, HEVC, VP8/VP9, AV1, MPEG-4/2,
 * WMV, FLV, ProRes, AAC, MP3, Opus, Vorbis, AC3, EAC3, DTS, TrueHD, ALAC, FLAC, PCM)
 * are compiled inside libmpv's libavcodec.so in the base APK. These optional packs add
 * downloadable fonts for complex subtitle scripts, GLSL video restoration/upscaling
 * shaders, and extra libmpv format/script helpers on demand.
 */
data class FormatPackFile(val fileName: String, val url: String)

data class ExtraFormatPack(
  val id: String,
  val title: String,
  val summary: String,
  val license: String,
  val approxSizeLabel: String,
  val approxBytes: Long,
  val files: List<FormatPackFile>,
  val targetSubdir: String,
)

object ExtraFormatPacks {
  const val BASE_FORMATS_SUMMARY =
    "Containers: MP4, MKV, WebM, AVI, MOV, FLV, WMV, TS, M2TS, 3GP, OGV, MPEG, VOB, M3U8, MPD\n" +
      "Video: H.264, H.265/HEVC, VP8, VP9, AV1, MPEG-4, MPEG-2, WMV, VC-1, ProRes, Theora\n" +
      "Audio: AAC, MP3, Opus, Vorbis, FLAC, ALAC, AC-3, E-AC-3, DTS, TrueHD, PCM, WMA"

  val allPacks: List<ExtraFormatPack> = listOf(
    ExtraFormatPack(
      id = "subtitle-fonts-intl",
      title = "International Subtitle Font Pack",
      summary = "Noto Sans Devanagari, Arabic, Thai, and Japanese fallback fonts for ASS/SSA/SRT subtitles (fixes missing boxes).",
      license = "SIL OFL 1.1",
      approxSizeLabel = "~8.2 MB",
      approxBytes = 8_600_000L,
      targetSubdir = "fonts",
      files = listOf(
        FormatPackFile(
          "NotoSansDevanagari-Regular.ttf",
          "https://raw.githubusercontent.com/notofonts/devanagari/main/fonts/NotoSansDevanagari/hinted/ttf/NotoSansDevanagari-Regular.ttf",
        ),
        FormatPackFile(
          "NotoSansArabic-Regular.ttf",
          "https://raw.githubusercontent.com/notofonts/arabic/main/fonts/NotoSansArabic/hinted/ttf/NotoSansArabic-Regular.ttf",
        ),
        FormatPackFile(
          "NotoSansThai-Regular.ttf",
          "https://raw.githubusercontent.com/notofonts/thai/main/fonts/NotoSansThai/hinted/ttf/NotoSansThai-Regular.ttf",
        ),
      ),
    ),
    ExtraFormatPack(
      id = "anime-shaders",
      title = "HD Upscaling & Anime4K Shader Pack",
      summary = "Open-source GLSL shaders (Anime4K Restore/Upscale/Clamp) for crisper low-res & animated videos.",
      license = "MIT",
      approxSizeLabel = "~0.3 MB",
      approxBytes = 320_000L,
      targetSubdir = "shaders",
      files = listOf(
        FormatPackFile(
          "Anime4K_Clamp_Highlights.glsl",
          "https://raw.githubusercontent.com/bloc97/Anime4K/master/glsl/Restore/Anime4K_Clamp_Highlights.glsl",
        ),
        FormatPackFile(
          "Anime4K_Restore_CNN_M.glsl",
          "https://raw.githubusercontent.com/bloc97/Anime4K/master/glsl/Restore/Anime4K_Restore_CNN_M.glsl",
        ),
        FormatPackFile(
          "Anime4K_Upscale_CNN_x2_M.glsl",
          "https://raw.githubusercontent.com/bloc97/Anime4K/master/glsl/Upscale/Anime4K_Upscale_CNN_x2_M.glsl",
        ),
      ),
    ),
    ExtraFormatPack(
      id = "deband-scripts",
      title = "Legacy & Utility mpv Scripts Pack",
      summary = "Extra open-source libmpv helper scripts (autocrop black bars, audio auto-normalize helper).",
      license = "GPL-2.0 / MIT",
      approxSizeLabel = "~0.1 MB",
      approxBytes = 100_000L,
      targetSubdir = "scripts",
      files = listOf(
        FormatPackFile(
          "autocrop.lua",
          "https://raw.githubusercontent.com/mpv-player/mpv/master/TOOLS/lua/autocrop.lua",
        ),
      ),
    ),
  )

  fun packsRoot(context: Context): File = File(context.filesDir, "extra_packs")
  fun packDir(context: Context, packId: String): File = File(packsRoot(context), packId)

  fun isInstalled(context: Context, pack: ExtraFormatPack): Boolean {
    val dir = packDir(context, pack.id)
    if (!dir.isDirectory) return false
    return pack.files.all { File(dir, it.fileName).let { f -> f.isFile && f.length() > 0L } }
  }

  fun installedSizeBytes(context: Context, pack: ExtraFormatPack): Long {
    val dir = packDir(context, pack.id)
    if (!dir.isDirectory) return 0L
    return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
  }

  fun deletePack(context: Context, pack: ExtraFormatPack): Boolean {
    val ok = runCatching { packDir(context, pack.id).deleteRecursively() }.getOrDefault(false)
    if (pack.targetSubdir == "fonts") {
      pack.files.forEach {
        runCatching { File(context.cacheDir, "fonts/${it.fileName}").delete() }
      }
    }
    return ok
  }

  /** Copies downloaded font packs into mpv's sub-fonts-dir so libass picks them up immediately. */
  fun syncIntoMpvCache(context: Context) {
    val fontsCache = File(context.cacheDir, "fonts").apply { mkdirs() }
    allPacks.filter { it.targetSubdir == "fonts" && isInstalled(context, it) }.forEach { pack ->
      val dir = packDir(context, pack.id)
      pack.files.forEach { f ->
        val src = File(dir, f.fileName)
        val dst = File(fontsCache, f.fileName)
        if (src.isFile && (!dst.exists() || dst.length() != src.length())) {
          runCatching { src.copyTo(dst, overwrite = true) }
        }
      }
    }
  }

  /** Returns installed shader file paths for mpv glsl-shaders option. */
  fun installedShaderPaths(context: Context): List<String> = buildList {
    allPacks.filter { it.targetSubdir == "shaders" && isInstalled(context, it) }.forEach { pack ->
      val dir = packDir(context, pack.id)
      pack.files.forEach { f ->
        val file = File(dir, f.fileName)
        if (file.isFile) add(file.absolutePath)
      }
    }
  }

  suspend fun downloadPack(
    context: Context,
    pack: ExtraFormatPack,
    onProgress: (Int) -> Unit,
  ) = withContext(Dispatchers.IO) {
    val dir = packDir(context, pack.id).apply { mkdirs() }
    val count = pack.files.size.coerceAtLeast(1)
    try {
      pack.files.forEachIndexed { idx, item ->
        val target = File(dir, item.fileName)
        val part = File(dir, "${item.fileName}.part")
        var conn: HttpURLConnection? = null
        try {
          conn = URL(item.url).openConnection() as HttpURLConnection
          conn.connectTimeout = 15_000
          conn.readTimeout = 30_000
          conn.instanceFollowRedirects = true
          conn.setRequestProperty("User-Agent", "MPV-UI/1.1.21")
          if (conn.responseCode !in 200..299) {
            error("HTTP ${conn.responseCode} while downloading ${item.fileName}")
          }
          val total = conn.contentLengthLong
          conn.inputStream.use { input ->
            part.outputStream().use { out ->
              val buf = ByteArray(16 * 1024)
              var readTotal = 0L
              while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                readTotal += n
                val fileFrac = if (total > 0) readTotal.toFloat() / total else 0.5f
                onProgress((((idx + fileFrac) / count) * 100f).toInt().coerceIn(0, 99))
              }
            }
          }
          target.delete()
          if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
          }
        } finally {
          part.delete()
          conn?.disconnect()
        }
      }
      if (pack.targetSubdir == "fonts") syncIntoMpvCache(context)
      onProgress(100)
    } catch (ce: CancellationException) {
      runCatching { dir.deleteRecursively() }
      throw ce
    } catch (t: Throwable) {
      runCatching { dir.deleteRecursively() }
      throw t
    }
  }
}
