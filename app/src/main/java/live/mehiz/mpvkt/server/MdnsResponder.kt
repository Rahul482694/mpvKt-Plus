package live.mehiz.mpvkt.server

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight RFC 6762 mDNS responder so LAN clients (Safari, macOS, iOS, Windows 10/11,
 * Linux Avahi, modern Android Chrome) can reach `http://<customName>.local:<port>` without
 * typing an IP address.
 */
class MdnsResponder(
  private val context: Context,
  rawHostLabel: String,
  private val ipv4Provider: () -> Inet4Address?,
) {
  private val hostLabel = sanitizeHostLabel(rawHostLabel)
  private val fqdn = "$hostLabel.local"
  private val running = AtomicBoolean(false)
  private var socket: MulticastSocket? = null
  private var multicastLock: WifiManager.MulticastLock? = null
  private var workerThread: Thread? = null

  fun start() {
    if (!running.compareAndSet(false, true)) return
    val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    multicastLock = runCatching {
      wifiManager?.createMulticastLock("mpv_ui_mdns")?.apply {
        setReferenceCounted(false)
        acquire()
      }
    }.getOrNull()

    workerThread = Thread({
      try {
        val group = InetAddress.getByName(MDNS_ADDR)
        val ms = MulticastSocket(MDNS_PORT).apply {
          reuseAddress = true
          soTimeout = 1000
          runCatching { joinGroup(group) }
        }
        socket = ms

        // Send initial gratuitous announcements so clients cache the name immediately.
        repeat(2) {
          ipv4Provider()?.let { ip -> sendAnnouncement(ms, group, ip, ttlSeconds = 120) }
          runCatching { Thread.sleep(250) }
        }

        val buffer = ByteArray(1500)
        while (running.get()) {
          val packet = DatagramPacket(buffer, buffer.size)
          try {
            ms.receive(packet)
            val data = packet.data.copyOf(packet.length)
            if (isMatchingQuery(data)) {
              val ip = ipv4Provider() ?: continue
              sendAnnouncement(ms, group, ip, ttlSeconds = 120)
            }
          } catch (_: java.net.SocketTimeoutException) {
            // Normal poll timeout so we exit promptly on stop().
          } catch (e: Exception) {
            if (running.get()) Log.w(TAG, "mDNS receive error: ${e.message}")
          }
        }

        // Send goodbye record (TTL=0) on clean shutdown.
        ipv4Provider()?.let { ip -> sendAnnouncement(ms, group, ip, ttlSeconds = 0) }
      } catch (e: Exception) {
        Log.w(TAG, "mDNS responder failed to start: ${e.message}")
      } finally {
        runCatching { socket?.leaveGroup(InetAddress.getByName(MDNS_ADDR)) }
        runCatching { socket?.close() }
        socket = null
        runCatching { multicastLock?.release() }
        multicastLock = null
      }
    }, "mpv-ui-mdns").apply {
      isDaemon = true
      start()
    }
  }

  fun stop() {
    if (!running.compareAndSet(true, false)) return
    runCatching { socket?.close() }
    workerThread?.join(1200)
    workerThread = null
    runCatching { multicastLock?.release() }
    multicastLock = null
  }

  private fun isMatchingQuery(packet: ByteArray): Boolean {
    if (packet.size < 12) return false
    val flags = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
    // QR bit == 0 means query.
    if ((flags and 0x8000) != 0) return false
    val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
    if (qdCount <= 0) return false

    var offset = 12
    repeat(qdCount.coerceAtMost(8)) {
      val (name, nextOffset) = readDnsName(packet, offset) ?: return false
      offset = nextOffset
      if (offset + 4 > packet.size) return false
      val qType = ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)
      offset += 4
      // Type A (1) or ANY (255)
      if ((qType == 1 || qType == 255) && name.equals(fqdn, ignoreCase = true)) {
        return true
      }
    }
    return false
  }

  private fun readDnsName(packet: ByteArray, start: Int): Pair<String, Int>? {
    val parts = mutableListOf<String>()
    var idx = start
    var endOffset = -1
    var jumps = 0
    while (idx < packet.size && jumps < 16) {
      val len = packet[idx].toInt() and 0xFF
      if (len == 0) {
        if (endOffset == -1) endOffset = idx + 1
        return parts.joinToString(".") to endOffset
      }
      if ((len and 0xC0) == 0xC0) {
        if (idx + 1 >= packet.size) return null
        val ptr = ((len and 0x3F) shl 8) or (packet[idx + 1].toInt() and 0xFF)
        if (endOffset == -1) endOffset = idx + 2
        idx = ptr
        jumps++
      } else {
        idx++
        if (idx + len > packet.size) return null
        parts += String(packet, idx, len, Charsets.UTF_8)
        idx += len
      }
    }
    return null
  }

  private fun sendAnnouncement(
    ms: MulticastSocket,
    group: InetAddress,
    ip: Inet4Address,
    ttlSeconds: Int,
  ) {
    val out = ByteArrayOutputStream(128)
    // Header: ID=0, Flags=0x8400 (Response + Authoritative), QD=0, AN=1, NS=0, AR=0
    out.write(byteArrayOf(0x00, 0x00, 0x84.toByte(), 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00))
    // Name: <hostLabel>.local
    for (label in fqdn.split('.')) {
      val bytes = label.toByteArray(Charsets.UTF_8)
      out.write(bytes.size)
      out.write(bytes)
    }
    out.write(0)
    // Type A (1), Class IN with cache-flush bit (0x8001)
    out.write(byteArrayOf(0x00, 0x01, 0x80.toByte(), 0x01))
    // TTL (4 bytes big-endian)
    out.write((ttlSeconds shr 24) and 0xFF)
    out.write((ttlSeconds shr 16) and 0xFF)
    out.write((ttlSeconds shr 8) and 0xFF)
    out.write(ttlSeconds and 0xFF)
    // RDLENGTH = 4, RDATA = IPv4 bytes
    val addr = ip.address
    out.write(byteArrayOf(0x00, 0x04, addr[0], addr[1], addr[2], addr[3]))

    val payload = out.toByteArray()
    runCatching {
      ms.send(DatagramPacket(payload, payload.size, group, MDNS_PORT))
    }
  }

  companion object {
    private const val TAG = "MdnsResponder"
    private const val MDNS_ADDR = "224.0.0.251"
    private const val MDNS_PORT = 5353

    fun sanitizeHostLabel(input: String): String {
      val cleaned = input
        .trim()
        .lowercase()
        .removeSuffix(".local")
        .replace(Regex("[^a-z0-9-]+"), "-")
        .replace(Regex("-+"), "-")
        .trim('-')
        .take(63)
      return cleaned.ifBlank { "mpvui" }
    }

    fun findLanIpv4(): Inet4Address? {
      return runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val preferred = listOf("wlan", "ap", "swlan", "eth", "en")
        val sorted = interfaces.sortedBy { iface ->
          val idx = preferred.indexOfFirst { iface.name.startsWith(it, ignoreCase = true) }
          if (idx >= 0) idx else preferred.size
        }
        for (iface in sorted) {
          if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
          val addrs = iface.inetAddresses?.toList().orEmpty()
          for (addr in addrs) {
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
              return@runCatching addr
            }
          }
        }
        null
      }.getOrNull()
    }
  }
}
