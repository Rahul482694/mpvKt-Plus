package live.mehiz.mpvkt.queue

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import live.mehiz.mpvkt.ui.home.MediaLibraryItem
import live.mehiz.mpvkt.ui.home.queryMediaLibrary
import org.json.JSONArray
import org.json.JSONObject

data class QueueItem(
  val uriString: String,
  val title: String,
  val durationMs: Long = 0L,
)

/**
 * Persistent manual playlist queue + natural-order same-folder auto-next episode helper.
 * Manual queue always takes priority over folder auto-next.
 */
object PlaybackQueue {
  private const val PREFS = "playback_queue"
  private const val KEY_ITEMS = "items"

  private val lock = Any()
  private var loaded = false

  private val _items = MutableStateFlow<List<QueueItem>>(emptyList())
  val items: StateFlow<List<QueueItem>> = _items.asStateFlow()

  fun ensureLoaded(context: Context) {
    synchronized(lock) {
      if (loaded) return
      loaded = true
      val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ITEMS, null)
      if (!raw.isNullOrBlank()) {
        runCatching {
          val arr = JSONArray(raw)
          _items.value = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("u").takeIf(String::isNotBlank) ?: return@mapNotNull null
            QueueItem(u, o.optString("t"), o.optLong("d"))
          }
        }
      }
    }
  }

  private fun persist(context: Context, list: List<QueueItem>) {
    _items.value = list
    val arr = JSONArray()
    list.forEach {
      arr.put(JSONObject().put("u", it.uriString).put("t", it.title).put("d", it.durationMs))
    }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putString(KEY_ITEMS, arr.toString())
      .apply()
  }

  fun toggle(context: Context, item: QueueItem) {
    ensureLoaded(context)
    synchronized(lock) {
      val current = _items.value
      val next = if (current.any { it.uriString == item.uriString }) {
        current.filterNot { it.uriString == item.uriString }
      } else {
        current + item
      }
      persist(context, next)
    }
  }

  fun removeAt(context: Context, index: Int) {
    ensureLoaded(context)
    synchronized(lock) {
      val current = _items.value.toMutableList()
      if (index in current.indices) {
        current.removeAt(index)
        persist(context, current)
      }
    }
  }

  fun move(context: Context, fromIndex: Int, toIndex: Int) {
    ensureLoaded(context)
    synchronized(lock) {
      val current = _items.value.toMutableList()
      if (fromIndex !in current.indices || toIndex !in current.indices) return
      val item = current.removeAt(fromIndex)
      current.add(toIndex, item)
      persist(context, current)
    }
  }

  fun clear(context: Context) {
    ensureLoaded(context)
    synchronized(lock) {
      persist(context, emptyList())
    }
  }

  fun badgeFor(uriString: String): Int? {
    val idx = _items.value.indexOfFirst { it.uriString == uriString }
    return if (idx >= 0) idx + 1 else null
  }

  /** Returns the next queued item after [currentUri], or null. */
  fun nextInQueue(currentUri: String?): QueueItem? {
    val list = _items.value
    if (list.isEmpty()) return null
    val idx = currentUri?.let { u -> list.indexOfFirst { it.uriString == u } } ?: -1
    return if (idx >= 0) list.getOrNull(idx + 1) else list.firstOrNull { it.uriString != currentUri }
  }

  /** Returns the previous queued item before [currentUri], or null. */
  fun prevInQueue(currentUri: String?): QueueItem? {
    val list = _items.value
    if (list.size < 2 || currentUri == null) return null
    val idx = list.indexOfFirst { it.uriString == currentUri }
    return if (idx > 0) list[idx - 1] else null
  }

  /**
   * Finds the next/previous episode in the exact same folder using natural sort
   * (e.g. ep 2 before ep 10, S01E02 before S01E10).
   */
  fun neighborInFolder(context: Context, currentUri: String?, offset: Int): QueueItem? {
    if (currentUri.isNullOrBlank() || (!currentUri.startsWith("content://") && !currentUri.startsWith("file://"))) {
      return null
    }
    return runCatching {
      val all = queryMediaLibrary(context)
      val current = all.firstOrNull { it.uri.toString() == currentUri } ?: return null
      val parent = folderOf(current)
      val siblings = all.filter { folderOf(it) == parent }
        .sortedWith { a, b -> naturalCompare(a.name, b.name) }
      val idx = siblings.indexOfFirst { it.uri.toString() == currentUri }
      val target = siblings.getOrNull(idx + offset) ?: return null
      QueueItem(target.uri.toString(), target.name, target.duration ?: 0L)
    }.getOrNull()
  }

  private fun folderOf(item: MediaLibraryItem): String =
    item.filePath?.substringBeforeLast('/', "") ?: item.path.orEmpty().trim('/')

  /** Natural alphanumeric comparison so "Ep 2" sorts before "Ep 10" and "S01E02" before "S01E10". */
  fun naturalCompare(a: String, b: String): Int {
    val ra = a.lowercase()
    val rb = b.lowercase()
    var ia = 0
    var ib = 0
    while (ia < ra.length && ib < rb.length) {
      val ca = ra[ia]
      val cb = rb[ib]
      if (ca.isDigit() && cb.isDigit()) {
        var ea = ia
        while (ea < ra.length && ra[ea].isDigit()) ea++
        var eb = ib
        while (eb < rb.length && rb[eb].isDigit()) eb++
        val na = ra.substring(ia, ea).trimStart('0').ifEmpty { "0" }
        val nb = rb.substring(ib, eb).trimStart('0').ifEmpty { "0" }
        if (na.length != nb.length) return na.length.compareTo(nb.length)
        val cmp = na.compareTo(nb)
        if (cmp != 0) return cmp
        ia = ea
        ib = eb
      } else {
        if (ca != cb) return ca.compareTo(cb)
        ia++
        ib++
      }
    }
    return ra.length.compareTo(rb.length)
  }

  fun toUri(item: QueueItem): Uri = Uri.parse(item.uriString)
}
