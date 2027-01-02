package live.mehiz.mpvkt.skip

import android.content.Context
import dev.vivvvek.seeker.Segment
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import live.mehiz.mpvkt.subs.SubtitleNameParser
import live.mehiz.mpvkt.subs.WyzieClient
import org.json.JSONArray
import org.json.JSONObject

enum class SkipKind(val label: String) {
  Intro("Skip Intro"),
  Recap("Skip Recap"),
  Outro("Skip Outro"),
}

data class SkipSegment(
  val kind: SkipKind,
  val startSec: Double,
  val endSec: Double,
  val source: String,
)

/**
 * Automatic Skip Intro / Outro timings resolver with zero manual configuration:
 * 1. Embedded chapter markers in the video file (instant, offline)
 * 2. TheIntroDB API v3 (TV shows & movies via Cinemeta IMDb id, 5k/day free, no key)
 * 3. AniSkip API v2 (anime via Jikan MAL id, free, no key)
 *
 * Results are cached per episode/title on disk for offline playback. Never guesses.
 */
object SkipTimingsResolver {
  private const val CACHE_FILE = "skip_cache.json"
  private const val MAX_CACHE_ENTRIES = 400
  private const val NEGATIVE_TTL_MS = 7L * 24L * 60L * 60L * 1000L

  private val INTRO_REGEX = Regex("""\b(intro|opening|op|theme\s*song)\b""", RegexOption.IGNORE_CASE)
  private val RECAP_REGEX = Regex("""\b(recap|previously\s+on)\b""", RegexOption.IGNORE_CASE)
  private val OUTRO_REGEX = Regex("""\b(outro|credits|ending|ed|end\s*credits)\b""", RegexOption.IGNORE_CASE)

  private val lock = Any()

  /** Layer 1: parse embedded chapter markers (instant, zero network). */
  fun fromChapters(chapters: List<Segment>, durationSec: Double): List<SkipSegment> {
    if (chapters.isEmpty() || durationSec <= 5.0) return emptyList()
    val result = mutableListOf<SkipSegment>()
    chapters.forEachIndexed { idx, seg ->
      val title = seg.name.trim()
      if (title.isEmpty()) return@forEachIndexed
      val start = seg.start.toDouble()
      val end = (chapters.getOrNull(idx + 1)?.start?.toDouble() ?: durationSec).coerceAtMost(durationSec)
      val len = end - start
      if (len < 5.0 || len > 360.0) return@forEachIndexed
      val kind = when {
        INTRO_REGEX.containsMatchIn(title) && start <= durationSec * 0.5 -> SkipKind.Intro
        RECAP_REGEX.containsMatchIn(title) && start <= durationSec * 0.5 -> SkipKind.Recap
        OUTRO_REGEX.containsMatchIn(title) && start >= durationSec * 0.6 -> SkipKind.Outro
        else -> null
      } ?: return@forEachIndexed
      result += SkipSegment(kind, start, end, source = "chapters")
    }
    return result
  }

  /** Resolves skip segments from cache -> chapters -> TheIntroDB -> AniSkip. */
  suspend fun resolve(
    context: Context,
    mediaTitle: String,
    chapters: List<Segment>,
    durationSec: Double,
    json: Json,
  ): List<SkipSegment> = withContext(Dispatchers.IO) {
    // Layer 1: embedded chapters always win immediately.
    val localChapters = fromChapters(chapters, durationSec)
    if (localChapters.isNotEmpty()) return@withContext localChapters

    val cleanTitle = mediaTitle.substringAfterLast('/').substringAfterLast('\\')
    if (cleanTitle.isBlank()) return@withContext emptyList()
    val cacheKey = cleanTitle.lowercase()

    // Check offline disk cache.
    readCache(context, cacheKey)?.let { return@withContext it }

    val query = SubtitleNameParser.searchQueryFrom(cleanTitle)
    if (query.length < 2) return@withContext emptyList()
    val se = SubtitleNameParser.seasonEpisode(cleanTitle)

    val found = mutableListOf<SkipSegment>()

    // Layer 2: TheIntroDB v3 via Cinemeta IMDb id.
    try {
      val wyzie = WyzieClient(json)
      val hits = wyzie.searchTitles(query)
      val hit = hits.firstOrNull { if (se != null) it.isSeries else !it.isSeries } ?: hits.firstOrNull()
      if (hit != null) {
        val url = buildString {
          append("https://api.theintrodb.org/v3/media?imdb_id=")
          append(URLEncoder.encode(hit.imdbId, "UTF-8"))
          if (se != null) append("&season=${se.first}&episode=${se.second}")
        }
        val body = httpGet(url)
        if (body != null) {
          found += parseTheIntroDb(body, durationSec, json)
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      // Best-effort network lookup; continue to AniSkip fallback.
    }

    // Layer 3: AniSkip v2 via Jikan anime lookup if TheIntroDB had nothing.
    if (found.isEmpty() && se != null) {
      try {
        val malId = lookupMalId(query, json)
        if (malId != null) {
          val ep = se.second
          val body = httpGet("https://api.aniskip.com/v2/skip-times/$malId/$ep?types=op&types=ed&types=recap&episodeLength=0")
          if (body != null) {
            found += parseAniSkip(body, durationSec, json)
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Throwable) {
        // Silent failure: never guess timings.
      }
    }

    writeCache(context, cacheKey, found)
    found
  }

  private fun parseTheIntroDb(body: String, durationSec: Double, json: Json): List<SkipSegment> {
    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
    val out = mutableListOf<SkipSegment>()
    fun take(key: String, kind: SkipKind) {
      val arr = root[key] as? JsonArray ?: return
      val first = arr.firstOrNull() as? JsonObject ?: return
      val startMs = first["start_ms"]?.jsonPrimitive?.longOrNull ?: return
      val endMs = first["end_ms"]?.jsonPrimitive?.longOrNull
        ?: if (kind == SkipKind.Outro && durationSec > 0) (durationSec * 1000).toLong() else return
      val start = startMs / 1000.0
      val end = (endMs / 1000.0).let { if (durationSec > 0) it.coerceAtMost(durationSec) else it }
      if (end - start >= 5.0) out += SkipSegment(kind, start, end, "theintrodb")
    }
    take("intro", SkipKind.Intro)
    take("recap", SkipKind.Recap)
    take("credits", SkipKind.Outro)
    return out
  }

  private fun lookupMalId(query: String, json: Json): Int? {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val body = httpGet("https://api.jikan.moe/v4/anime?q=$encoded&limit=3") ?: return null
    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val data = root["data"] as? JsonArray ?: return null
    return (data.firstOrNull() as? JsonObject)?.get("mal_id")?.jsonPrimitive?.intOrNull
  }

  private fun parseAniSkip(body: String, durationSec: Double, json: Json): List<SkipSegment> {
    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
    val results = root["results"] as? JsonArray ?: return emptyList()
    val out = mutableListOf<SkipSegment>()
    for (el in results) {
      val obj = el as? JsonObject ?: continue
      val skipType = obj["skipType"]?.jsonPrimitive?.contentOrNull ?: continue
      val interval = obj["interval"]?.jsonObject ?: continue
      val startRaw = interval["startTime"]?.jsonPrimitive?.doubleOrNull ?: continue
      val endRaw = interval["endTime"]?.jsonPrimitive?.doubleOrNull ?: continue
      val refLen = obj["episodeLength"]?.jsonPrimitive?.doubleOrNull ?: 0.0
      val scale = if (refLen > 30.0 && durationSec > 30.0) durationSec / refLen else 1.0
      val start = startRaw * scale
      val end = (endRaw * scale).let { if (durationSec > 0) it.coerceAtMost(durationSec) else it }
      if (end - start < 5.0) continue
      val kind = when (skipType) {
        "op", "mixed-op" -> SkipKind.Intro
        "ed", "mixed-ed" -> SkipKind.Outro
        "recap" -> SkipKind.Recap
        else -> null
      } ?: continue
      out += SkipSegment(kind, start, end, "aniskip")
    }
    return out
  }

  private fun httpGet(url: String): String? {
    var conn: HttpURLConnection? = null
    return try {
      conn = URL(url).openConnection() as HttpURLConnection
      conn.connectTimeout = 8_000
      conn.readTimeout = 8_000
      conn.setRequestProperty("User-Agent", "MPV-UI/1.1.21")
      if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
    } catch (_: Throwable) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun cacheFile(context: Context): File = File(context.filesDir, CACHE_FILE)

  private fun readCache(context: Context, key: String): List<SkipSegment>? = synchronized(lock) {
    try {
      val file = cacheFile(context)
      if (!file.isFile) return null
      val root = JSONObject(file.readText())
      val entry = root.optJSONObject(key) ?: return null
      val savedAt = entry.optLong("ts")
      val arr = entry.optJSONArray("segments") ?: return null
      if (arr.length() == 0 && System.currentTimeMillis() - savedAt > NEGATIVE_TTL_MS) return null
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val kind = runCatching { SkipKind.valueOf(o.getString("k")) }.getOrNull() ?: return@mapNotNull null
        SkipSegment(kind, o.getDouble("s"), o.getDouble("e"), o.optString("src"))
      }
    } catch (_: Throwable) {
      null
    }
  }

  private fun writeCache(context: Context, key: String, segments: List<SkipSegment>) = synchronized(lock) {
    try {
      val file = cacheFile(context)
      val root = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()
      val arr = JSONArray()
      segments.forEach {
        arr.put(JSONObject().put("k", it.kind.name).put("s", it.startSec).put("e", it.endSec).put("src", it.source))
      }
      root.put(key, JSONObject().put("ts", System.currentTimeMillis()).put("segments", arr))
      while (root.length() > MAX_CACHE_ENTRIES) {
        val firstKey = root.keys().asSequence().firstOrNull() ?: break
        root.remove(firstKey)
      }
      file.writeText(root.toString())
    } catch (_: Throwable) {
      // Cache write is best-effort.
    }
  }

  fun cacheSizeBytes(context: Context): Long = runCatching {
    cacheFile(context).takeIf { it.isFile }?.length() ?: 0L
  }.getOrDefault(0L)

  fun clearCache(context: Context) {
    synchronized(lock) {
      runCatching { cacheFile(context).delete() }
    }
  }
}
