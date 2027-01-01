package live.mehiz.mpvkt.server

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight RFC 6762 mDNS responder bound explicitly to the active Wi-Fi/hotspot interface
 * so LAN clients supporting mDNS (macOS, iOS, Windows 10/11, Linux Avahi, smart TVs) can reach
 * `http://<customName>.local:<port>`.
 *
 * Also answers unicast (QU) queries directly and sends periodic keepalive announcements.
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
  private var joinedInterface: NetworkInterface? = null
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
        val groupSock = InetSocketAddress(group, MDNS_PORT)
        val lanInfo = findLanInterfaceAndIpv4()
        val ms = MulticastSocket(null).apply {
          reuseAddress = true
          soTimeout = 1000
          bind(InetSocketAddress(MDNS_PORT))
          if (lanInfo != null) {
            runCatching {
              networkInterface = lanInfo.first
              joinGroup(groupSock, lanInfo.first)
              joinedInterface = lanInfo.first
            }.onFailure {
              runCatching { joinGroup(group) }
            }
          } else {
            runCatching { joinGroup(group) }
          }
        }
        socket = ms

        // Send initial gratuitous announcements so clients cache the name immediately.
        repeat(3) {
          ipv4Provider()?.let { ip -> sendResponse(ms, group, MDNS_PORT, ip, ttlSeconds = 120) }
          runCatching { Thread.sleep(250) }
        }

        val buffer = ByteArray(1500)
        var lastAnnounceMs = System.currentTimeMillis()
        while (running.get()) {
          val packet = DatagramPacket(buffer, buffer.size)
          try {
            ms.receive(packet)
            val data = packet.data.copyOf(packet.length)
            val match = matchQuery(data)
            if (match != null) {
              val ip = ipv4Provider() ?: continue
              if (match.unicastRequested && packet.address != null && packet.port > 0) {
                sendResponse(ms, packet.address, packet.port, ip, ttlSeconds = 120)
              }
              sendResponse(ms, group, MDNS_PORT, ip, ttlSeconds = 120)
            }
          } catch (_: java.net.SocketTimeoutException) {
            // Normal poll timeout so we exit promptly on stop().
          } catch (e: Exception) {
            if (running.get()) Log.w(TAG, "mDNS receive error: ${e.message}")
          }

          val now = System.currentTimeMillis()
          if (running.get() && now - lastAnnounceMs > 30_000L) {
            lastAnnounceMs = now
            ipv4Provider()?.let { ip -> sendResponse(ms, group, MDNS_PORT, ip, ttlSeconds = 120) }
          }
        }

        // Send goodbye record (TTL=0) on clean shutdown.
        ipv4Provider()?.let { ip -> sendResponse(ms, group, MDNS_PORT, ip, ttlSeconds = 0) }
      } catch (e: Exception) {
        Log.w(TAG, "mDNS responder failed to start: ${e.message}")
      } finally {
        runCatching {
          val group = InetAddress.getByName(MDNS_ADDR)
          val iface = joinedInterface
          if (iface != null) {
            socket?.leaveGroup(InetSocketAddress(group, MDNS_PORT), iface)
          } else {
            socket?.leaveGroup(group)
          }
        }
        joinedInterface = null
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

  private data class QueryMatch(val unicastRequested: Boolean)

  private fun matchQuery(packet: ByteArray): QueryMatch? {
    if (packet.size < 12) return null
    val flags = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
    // QR bit == 0 means query.
    if ((flags and 0x8000) != 0) return null
    val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
    if (qdCount <= 0) return null

    var offset = 12
    repeat(qdCount.coerceAtMost(8)) {
      val (name, nextOffset) = readDnsName(packet, offset) ?: return null
      offset = nextOffset
      if (offset + 4 > packet.size) return null
      val qType = ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)
      val qClass = ((packet[offset + 2].toInt() and 0xFF) shl 8) or (packet[offset + 3].toInt() and 0xFF)
      offset += 4
      // Type A (1) or ANY (255)
      if ((qType == 1 || qType == 255) && name.equals(fqdn, ignoreCase = true)) {
        val qu = (qClass and 0x8000) != 0
        return QueryMatch(unicastRequested = qu)
      }
    }
    return null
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

  private fun sendResponse(
    ms: MulticastSocket,
    target: InetAddress,
    port: Int,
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
      ms.send(DatagramPacket(payload, payload.size, target, port))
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

    fun findLanInterfaceAndIpv4(): Pair<NetworkInterface, Inet4Address>? {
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
              return@runCatching iface to addr
            }
          }
        }
        null
      }.getOrNull()
    }

    fun findLanIpv4(): Inet4Address? = findLanInterfaceAndIpv4()?.second
  }
}
