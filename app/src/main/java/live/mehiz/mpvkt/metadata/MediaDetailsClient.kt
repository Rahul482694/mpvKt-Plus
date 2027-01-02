package live.mehiz.mpvkt.metadata

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.subs.SubtitleNameParser
import live.mehiz.mpvkt.subs.TitleHit
import live.mehiz.mpvkt.subs.WyzieClient
import org.json.JSONArray
import org.json.JSONObject

data class CastMember(
  val name: String,
  val character: String = "",
  val photoUrl: String? = null,
)

data class EpisodeDetails(
  val season: Int,
  val episode: Int,
  val title: String,
  val airDate: String = "",
  val overview: String = "",
  val stillUrl: String? = null,
)

data class FullMediaDetails(
  val imdbId: String,
  val title: String,
  val year: String = "",
  val isSeries: Boolean = false,
  val rating: String = "",
  val runtime: String = "",
  val genres: List<String> = emptyList(),
  val plot: String = "",
  val director: String = "",
  val cast: List<CastMember> = emptyList(),
  val posterUrl: String? = null,
  val backdropUrl: String? = null,
  val episode: EpisodeDetails? = null,
)

/**
 * Fetches rich movie/show/episode details with zero API key or account required:
 * - Cinemeta (v3-cinemeta.strem.io/meta/...) — IMDb id, poster, backdrop, rating, runtime, genres, plot, director, cast
 * - TVMaze (api.tvmaze.com) — free cast photos and episode stills/air dates/overviews for TV series
 *
 * Cache hygiene:
 * - Stored under cacheDir/media-details/ capped at 30 MB (oldest-unused deleted first)
 * - Unused entries older than 7 days are automatically deleted
 * - Hooks provided for file delete, file rename, and move-to-private cleanup
 * - Never caches misses or offline failures
 */
object MediaDetailsClient {
  private const val CACHE_DIR = "media-details"
  private const val PICKS_PREFS = "media_details_picks"
  private const val MAX_CACHE_BYTES = 30L * 1024L * 1024L
  private const val EXPIRY_MS = 7L * 24L * 60L * 60L * 1000L

  private val lock = Any()

  fun cacheDir(context: Context): File = File(context.cacheDir, CACHE_DIR)

  private fun keyFor(fileName: String): String {
    val clean = fileName.substringAfterLast('/').substringAfterLast('\\').lowercase()
    val md = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray())
    return md.take(16).joinToString("") { "%02x".format(it) }
  }

  private fun cacheFile(context: Context, fileName: String): File =
    File(cacheDir(context), "${keyFor(fileName)}.json")

  fun rememberPick(context: Context, fileName: String, imdbId: String, isSeries: Boolean) {
    val key = keyFor(fileName)
    context.getSharedPreferences(PICKS_PREFS, Context.MODE_PRIVATE).edit()
      .putString(key, "$imdbId|${if (isSeries) "series" else "movie"}")
      .apply()
  }

  fun rememberedPick(context: Context, fileName: String): Pair<String, Boolean>? {
    val raw = context.getSharedPreferences(PICKS_PREFS, Context.MODE_PRIVATE)
      .getString(keyFor(fileName), null) ?: return null
    val parts = raw.split("|")
    if (parts.size != 2) return null
    return parts[0] to (parts[1] == "series")
  }

  fun deleteCacheFor(context: Context, fileName: String) {
    synchronized(lock) {
      runCatching { cacheFile(context, fileName).delete() }
      context.getSharedPreferences(PICKS_PREFS, Context.MODE_PRIVATE).edit()
        .remove(keyFor(fileName)).apply()
    }
  }

  fun renameCache(context: Context, oldName: String, newName: String) {
    synchronized(lock) {
      val oldFile = cacheFile(context, oldName)
      val newFile = cacheFile(context, newName)
      if (oldFile.isFile) {
        runCatching { oldFile.copyTo(newFile, overwrite = true); oldFile.delete() }
      }
      val prefs = context.getSharedPreferences(PICKS_PREFS, Context.MODE_PRIVATE)
      val pick = prefs.getString(keyFor(oldName), null)
      if (pick != null) {
        prefs.edit().remove(keyFor(oldName)).putString(keyFor(newName), pick).apply()
      }
    }
  }

  fun pruneCache(context: Context) {
    synchronized(lock) {
      val dir = cacheDir(context)
      if (!dir.isDirectory) return
      val now = System.currentTimeMillis()
      val files = dir.listFiles()?.filter { it.isFile } ?: return
      for (f in files) {
        if (now - f.lastModified() > EXPIRY_MS) runCatching { f.delete() }
      }
      val remaining = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()
      var total = remaining.sumOf { it.length() }
      for (f in remaining) {
        if (total <= MAX_CACHE_BYTES) break
        val s = f.length()
        if (f.delete()) total -= s
      }
    }
  }

  fun cacheSizeBytes(context: Context): Long = runCatching {
    cacheDir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
  }.getOrDefault(0L)

  fun clearCache(context: Context) {
    synchronized(lock) {
      runCatching { cacheDir(context).deleteRecursively() }
      context.getSharedPreferences(PICKS_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
  }

  fun isOnWifi(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val net = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(net) ?: return false
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
  }.getOrDefault(false)

  fun readCached(context: Context, fileName: String): FullMediaDetails? = synchronized(lock) {
    val f = cacheFile(context, fileName)
    if (!f.isFile) return null
    if (System.currentTimeMillis() - f.lastModified() > EXPIRY_MS) {
      runCatching { f.delete() }
      return null
    }
    runCatching {
      f.setLastModified(System.currentTimeMillis())
      fromJson(JSONObject(f.readText()))
    }.getOrNull()
  }

  suspend fun searchMatches(fileName: String, json: Json): List<TitleHit> = withContext(Dispatchers.IO) {
    val query = SubtitleNameParser.searchQueryFrom(fileName)
    if (query.length < 2) return@withContext emptyList()
    runCatching { WyzieClient(json).searchTitles(query) }.getOrDefault(emptyList())
  }

  suspend fun fetchDetails(
    context: Context,
    fileName: String,
    json: Json,
    forcedImdbId: String? = null,
    forcedIsSeries: Boolean? = null,
  ): FullMediaDetails? = withContext(Dispatchers.IO) {
    if (forcedImdbId == null) {
      readCached(context, fileName)?.let { return@withContext it }
    }
    pruneCache(context)
    val se = SubtitleNameParser.seasonEpisode(fileName)
    val picked = if (forcedImdbId != null && forcedIsSeries != null) {
      forcedImdbId to forcedIsSeries
    } else {
      rememberedPick(context, fileName)
    }

    val target: Pair<String, Boolean> = picked ?: run {
      val matches = searchMatches(fileName, json)
      val best = matches.firstOrNull { if (se != null) it.isSeries else !it.isSeries }
        ?: matches.firstOrNull()
        ?: return@withContext null
      best.imdbId to best.isSeries
    }

    val (imdbId, isSeries) = target
    try {
      val type = if (isSeries) "series" else "movie"
      val body = httpGet("https://v3-cinemeta.strem.io/meta/$type/$imdbId.json") ?: return@withContext null
      val meta = JSONObject(body).optJSONObject("meta") ?: return@withContext null

      val genres = meta.optJSONArray("genres")?.let { arr ->
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
      }.orEmpty()

      val directors = meta.optJSONArray("director")?.let { arr ->
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
      }.orEmpty().joinToString(", ")

      var cast = meta.optJSONArray("cast")?.let { arr ->
        (0 until arr.length()).take(12).mapNotNull { idx ->
          arr.optString(idx).takeIf(String::isNotBlank)?.let { CastMember(name = it) }
        }
      }.orEmpty()

      var episodeDetails: EpisodeDetails? = null
      if (isSeries && se != null) {
        val videos = meta.optJSONArray("videos")
        if (videos != null) {
          for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            if (v.optInt("season") == se.first && v.optInt("episode") == se.second) {
              episodeDetails = EpisodeDetails(
                season = se.first,
                episode = se.second,
                title = v.optString("name").ifBlank { v.optString("title").ifBlank { "Episode ${se.second}" } },
                airDate = v.optString("released").substringBefore("T"),
                overview = v.optString("overview").ifBlank { v.optString("description") },
                stillUrl = v.optString("thumbnail").ifBlank { null },
              )
              break
            }
          }
        }
        // Enrich series cast photos & episode still via zero-key TVMaze API.
        runCatching {
          val showJson = httpGet("https://api.tvmaze.com/lookup/shows?imdb=$imdbId")
          if (showJson != null) {
            val showObj = JSONObject(showJson)
            val showId = showObj.optInt("id")
            if (showId > 0) {
              httpGet("https://api.tvmaze.com/shows/$showId/cast")?.let { castJson ->
                val cArr = JSONArray(castJson)
                val enriched = (0 until cArr.length()).take(12).mapNotNull { idx ->
                  val row = cArr.optJSONObject(idx) ?: return@mapNotNull null
                  val person = row.optJSONObject("person") ?: return@mapNotNull null
                  val name = person.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
                  val charName = row.optJSONObject("character")?.optString("name").orEmpty()
                  val photo = person.optJSONObject("image")?.optString("medium")?.ifBlank { null }
                  CastMember(name = name, character = charName, photoUrl = photo)
                }
                if (enriched.isNotEmpty()) cast = enriched
              }
              if (episodeDetails == null || episodeDetails.stillUrl == null) {
                httpGet("https://api.tvmaze.com/shows/$showId/episodebynumber?season=${se.first}&number=${se.second}")
                  ?.let { epJson ->
                    val ep = JSONObject(epJson)
                    val cleanOverview = ep.optString("summary").replace(Regex("<[^>]*>"), "").trim()
                    episodeDetails = EpisodeDetails(
                      season = se.first,
                      episode = se.second,
                      title = ep.optString("name").ifBlank { episodeDetails?.title ?: "Episode ${se.second}" },
                      airDate = ep.optString("airdate").ifBlank { episodeDetails?.airDate.orEmpty() },
                      overview = cleanOverview.ifBlank { episodeDetails?.overview.orEmpty() },
                      stillUrl = ep.optJSONObject("image")?.optString("medium")?.ifBlank { null }
                        ?: episodeDetails?.stillUrl,
                    )
                  }
              }
            }
          }
        }
      }

      val details = FullMediaDetails(
        imdbId = imdbId,
        title = meta.optString("name").ifBlank { fileName },
        year = meta.optString("releaseInfo").ifBlank { meta.optString("year") },
        isSeries = isSeries,
        rating = meta.optString("imdbRating"),
        runtime = meta.optString("runtime"),
        genres = genres,
        plot = meta.optString("description"),
        director = directors,
        cast = cast,
        posterUrl = meta.optString("poster").ifBlank { null },
        backdropUrl = meta.optString("background").ifBlank { null },
        episode = episodeDetails,
      )
      synchronized(lock) {
        val dir = cacheDir(context).apply { mkdirs() }
        File(dir, "${keyFor(fileName)}.json").writeText(toJson(details).toString())
      }
      if (forcedImdbId != null) {
        rememberPick(context, fileName, imdbId, isSeries)
      }
      details
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      null
    }
  }

  private fun httpGet(url: String): String? {
    var conn: HttpURLConnection? = null
    return try {
      conn = URL(url).openConnection() as HttpURLConnection
      conn.connectTimeout = 8_000
      conn.readTimeout = 8_000
      conn.instanceFollowRedirects = true
      conn.setRequestProperty("User-Agent", "MPV-UI/1.1.21")
      if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
    } catch (_: Throwable) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun toJson(d: FullMediaDetails): JSONObject = JSONObject().apply {
    put("imdbId", d.imdbId)
    put("title", d.title)
    put("year", d.year)
    put("isSeries", d.isSeries)
    put("rating", d.rating)
    put("runtime", d.runtime)
    put("genres", JSONArray(d.genres))
    put("plot", d.plot)
    put("director", d.director)
    put("posterUrl", d.posterUrl ?: "")
    put("backdropUrl", d.backdropUrl ?: "")
    put(
      "cast",
      JSONArray().apply {
        d.cast.forEach {
          put(JSONObject().put("n", it.name).put("c", it.character).put("p", it.photoUrl ?: ""))
        }
      },
    )
    d.episode?.let { ep ->
      put(
        "episode",
        JSONObject()
          .put("s", ep.season)
          .put("e", ep.episode)
          .put("t", ep.title)
          .put("a", ep.airDate)
          .put("o", ep.overview)
          .put("i", ep.stillUrl ?: ""),
      )
    }
  }

  private fun fromJson(o: JSONObject): FullMediaDetails {
    val gArr = o.optJSONArray("genres")
    val genres = if (gArr != null) (0 until gArr.length()).mapNotNull { gArr.optString(it).takeIf(String::isNotBlank) } else emptyList()
    val cArr = o.optJSONArray("cast")
    val cast = if (cArr != null) {
      (0 until cArr.length()).mapNotNull { i ->
        val co = cArr.optJSONObject(i) ?: return@mapNotNull null
        CastMember(co.optString("n"), co.optString("c"), co.optString("p").ifBlank { null })
      }
    } else emptyList()
    val epObj = o.optJSONObject("episode")
    val episode = epObj?.let {
      EpisodeDetails(
        season = it.optInt("s"),
        episode = it.optInt("e"),
        title = it.optString("t"),
        airDate = it.optString("a"),
        overview = it.optString("o"),
        stillUrl = it.optString("i").ifBlank { null },
      )
    }
    return FullMediaDetails(
      imdbId = o.optString("imdbId"),
      title = o.optString("title"),
      year = o.optString("year"),
      isSeries = o.optBoolean("isSeries"),
      rating = o.optString("rating"),
      runtime = o.optString("runtime"),
      genres = genres,
      plot = o.optString("plot"),
      director = o.optString("director"),
      cast = cast,
      posterUrl = o.optString("posterUrl").ifBlank { null },
      backdropUrl = o.optString("backdropUrl").ifBlank { null },
      episode = episode,
    )
  }
}
