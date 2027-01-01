package live.mehiz.mpvkt.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import live.mehiz.mpvkt.MainActivity
import live.mehiz.mpvkt.R

data class LocalServerState(
  val running: Boolean = false,
  val hostName: String = DEFAULT_SERVER_NAME,
  val port: Int = LocalMediaServer.DEFAULT_PORT,
  val mdnsUrl: String = "",
  val lanFallbackUrl: String? = null,
  val videoCount: Int = 0,
  val error: String? = null,
)

const val LOCAL_SERVER_PREFS = "local_media_server"
const val KEY_SERVER_NAME = "server_name"
const val DEFAULT_SERVER_NAME = "mpvui"

class LocalMediaServerService : Service() {

  private var httpServer: LocalMediaServer? = null
  private var mdnsResponder: MdnsResponder? = null
  private var nsdManager: NsdManager? = null
  private var nsdListener: NsdManager.RegistrationListener? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopServer()
      stopSelf()
      return START_NOT_STICKY
    }

    val rawName = intent?.getStringExtra(EXTRA_SERVER_NAME)
      ?: getSharedPreferences(LOCAL_SERVER_PREFS, MODE_PRIVATE)
        .getString(KEY_SERVER_NAME, DEFAULT_SERVER_NAME)
      ?: DEFAULT_SERVER_NAME
    val hostLabel = MdnsResponder.sanitizeHostLabel(rawName)

    startForeground(
      NOTIFICATION_ID,
      buildNotification("Starting $hostLabel.local…"),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      } else {
        0
      },
    )

    val gen = startGeneration.incrementAndGet()
    stopServerInternal()
    Thread({
      try {
        val server = LocalMediaServer(
          context = applicationContext,
          serverName = hostLabel,
          onCatalogUpdated = { count ->
            if (startGeneration.get() == gen) {
              _state.value = _state.value.copy(videoCount = count)
            }
          },
        )
        val port = server.start(LocalMediaServer.DEFAULT_PORT)
        if (startGeneration.get() != gen) {
          runCatching { server.stop() }
          return@Thread
        }
        httpServer = server

        val mdns = MdnsResponder(applicationContext, hostLabel) { MdnsResponder.findLanIpv4() }
        mdns.start()
        if (startGeneration.get() != gen) {
          runCatching { mdns.stop() }
          runCatching { server.stop() }
          return@Thread
        }
        mdnsResponder = mdns

        registerNsd(hostLabel, port)

        val mdnsUrl = "http://$hostLabel.local:$port"
        val lanIp = MdnsResponder.findLanIpv4()?.hostAddress
        val fallback = lanIp?.let { "http://$it:$port" }

        if (startGeneration.get() == gen) {
          _state.value = LocalServerState(
            running = true,
            hostName = hostLabel,
            port = port,
            mdnsUrl = mdnsUrl,
            lanFallbackUrl = fallback,
            videoCount = _state.value.videoCount,
            error = null,
          )
          notifyUpdated("Broadcasting at $mdnsUrl")
        }
      } catch (e: Exception) {
        if (startGeneration.get() != gen) return@Thread
        Log.w(TAG, "Failed to start LocalMediaServer", e)
        _state.value = LocalServerState(
          running = false,
          hostName = hostLabel,
          error = e.message ?: e.javaClass.simpleName,
        )
        stopServerInternal()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
      }
    }, "mpv-ui-server-start").apply {
      isDaemon = true
      start()
    }
    return START_STICKY
  }

  override fun onDestroy() {
    startGeneration.incrementAndGet()
    stopServer()
    super.onDestroy()
  }

  private fun stopServer() {
    startGeneration.incrementAndGet()
    stopServerInternal()
    _state.value = _state.value.copy(
      running = false,
      mdnsUrl = "",
      lanFallbackUrl = null,
    )
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
  }

  private fun stopServerInternal() {
    unregisterNsd()
    runCatching { mdnsResponder?.stop() }
    mdnsResponder = null
    runCatching { httpServer?.stop() }
    httpServer = null
  }

  private fun registerNsd(serviceName: String, port: Int) {
    val manager = getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
    nsdManager = manager
    val info = NsdServiceInfo().apply {
      this.serviceName = serviceName
      serviceType = "_http._tcp."
      this.port = port
    }
    val listener = object : NsdManager.RegistrationListener {
      override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
        Log.i(TAG, "NSD registered: ${serviceInfo.serviceName}")
      }

      override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
        Log.w(TAG, "NSD registration failed: $errorCode")
      }

      override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
      override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
    }
    nsdListener = listener
    runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
  }

  private fun unregisterNsd() {
    val manager = nsdManager
    val listener = nsdListener
    if (manager != null && listener != null) {
      runCatching { manager.unregisterService(listener) }
    }
    nsdListener = null
    nsdManager = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(NotificationManager::class.java) ?: return
      if (nm.getNotificationChannel(CHANNEL_ID) == null) {
        nm.createNotificationChannel(
          NotificationChannel(
            CHANNEL_ID,
            "Local media server",
            NotificationManager.IMPORTANCE_LOW,
          ),
        )
      }
    }
  }

  private fun notifyUpdated(text: String) {
    val nm = getSystemService(NotificationManager::class.java) ?: return
    nm.notify(NOTIFICATION_ID, buildNotification(text))
  }

  private fun buildNotification(text: String): Notification {
    val openIntent = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val stopIntent = PendingIntent.getService(
      this,
      1,
      Intent(this, LocalMediaServerService::class.java).apply { action = ACTION_STOP },
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle("MPV UI Local Server")
      .setContentText(text)
      .setOngoing(true)
      .setContentIntent(openIntent)
      .addAction(0, "Stop", stopIntent)
      .build()
  }

  companion object {
    private const val TAG = "LocalMediaServerSvc"
    private const val CHANNEL_ID = "mpv_ui_local_server"
    private const val NOTIFICATION_ID = 4207
    const val ACTION_START = "live.mehiz.mpvkt.action.LOCAL_SERVER_START"
    const val ACTION_STOP = "live.mehiz.mpvkt.action.LOCAL_SERVER_STOP"
    const val EXTRA_SERVER_NAME = "server_name"

    private val startGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val _state = MutableStateFlow(LocalServerState())
    val state: StateFlow<LocalServerState> = _state.asStateFlow()

    fun savedName(context: Context): String {
      val raw = context.getSharedPreferences(LOCAL_SERVER_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_SERVER_NAME, DEFAULT_SERVER_NAME)
        ?: DEFAULT_SERVER_NAME
      return MdnsResponder.sanitizeHostLabel(raw)
    }

    fun saveName(context: Context, name: String): String {
      val clean = MdnsResponder.sanitizeHostLabel(name)
      context.getSharedPreferences(LOCAL_SERVER_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SERVER_NAME, clean)
        .apply()
      return clean
    }

    fun start(context: Context, name: String) {
      val clean = saveName(context, name)
      val intent = Intent(context, LocalMediaServerService::class.java).apply {
        action = ACTION_START
        putExtra(EXTRA_SERVER_NAME, clean)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, LocalMediaServerService::class.java))
    }
  }
}
