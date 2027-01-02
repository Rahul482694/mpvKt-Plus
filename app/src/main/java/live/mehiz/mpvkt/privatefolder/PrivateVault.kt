package live.mehiz.mpvkt.privatefolder

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PrivateVideoItem(
  val id: String,
  val storedFileName: String,
  val originalName: String,
  val mimeType: String,
  val originalSize: Long,
  val durationMs: Long,
  val addedAt: Long,
)

/**
 * Hidden private encrypted folder using single-file `.mpvui` containers:
 * - One single AES-256-CTR encrypted file per video inside app-private filesDir/private_vault/.
 * - Key lives in Android Keystore (never leaves hardware-backed keystore when available).
 * - Zero re-encoding, zero quality loss.
 * - On-the-fly loopback HTTP/1.1 Range (206) decryption proxy supports instant start & seeking
 *   without ever decrypting the full file to disk.
 * - Outside MPV UI, renaming a `.mpvui` file to `.mp4`/`.mkv` yields random ciphertext that VLC
 *   or any other player cannot play.
 */
object PrivateVault {
  private const val PREFS = "private_vault_prefs"
  private const val KEY_PIN_HASH = "pin_hash"
  private const val KEY_PIN_SALT = "pin_salt"
  private const val KEYSTORE_ALIAS = "mpvui_private_vault_aes256"
  private const val VAULT_DIR = "private_vault"
  private const val INDEX_FILE = "vault_index.enc"

  private const val MAGIC = "MPVUI1" // 6 bytes
  private const val HEADER_SIZE = 32 // 6 magic + 2 version/flags + 16 IV + 8 original size

  private val lock = Any()
  private var activeProxy: DecryptRangeProxy? = null

  fun isPinSet(context: Context): Boolean =
    !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PIN_HASH, null).isNullOrBlank()

  fun setPin(context: Context, pin: String) {
    require(pin.length == 4 && pin.all(Char::isDigit)) { "PIN must be 4 digits" }
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()
    val hash = hashPin(pin, salt)
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putString(KEY_PIN_SALT, salt)
      .putString(KEY_PIN_HASH, hash)
      .apply()
  }

  fun verifyPin(context: Context, pin: String): Boolean {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val salt = prefs.getString(KEY_PIN_SALT, null) ?: return false
    val saved = prefs.getString(KEY_PIN_HASH, null) ?: return false
    return MessageDigest.isEqual(hashPin(pin, salt).toByteArray(), saved.toByteArray())
  }

  fun removePin(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .remove(KEY_PIN_HASH)
      .remove(KEY_PIN_SALT)
      .apply()
  }

  private fun hashPin(pin: String, salt: String): String {
    val md = MessageDigest.getInstance("SHA-256")
    return md.digest("$salt:$pin:mpvui-vault".toByteArray()).toHex()
  }

  private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

  private fun vaultDir(context: Context): File = File(context.filesDir, VAULT_DIR).apply { mkdirs() }

  private fun getOrCreateKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
    val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    val spec = KeyGenParameterSpec.Builder(
      KEYSTORE_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_CTR)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .setRandomizedEncryptionRequired(false)
      .build()
    kg.init(spec)
    return kg.generateKey()
  }

  fun listItems(context: Context): List<PrivateVideoItem> = synchronized(lock) {
    readIndexLocked(context).sortedByDescending { it.addedAt }
  }

  private fun readIndexLocked(context: Context): List<PrivateVideoItem> {
    val file = File(vaultDir(context), INDEX_FILE)
    if (!file.isFile) return emptyList()
    return runCatching {
      val raw = file.readBytes()
      if (raw.size <= HEADER_SIZE) return emptyList()
      val iv = raw.copyOfRange(8, 24)
      val cipher = Cipher.getInstance("AES/CTR/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), IvParameterSpec(iv))
      val plain = cipher.doFinal(raw, HEADER_SIZE, raw.size - HEADER_SIZE).decodeToString()
      val arr = JSONArray(plain)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        PrivateVideoItem(
          id = o.getString("id"),
          storedFileName = o.getString("f"),
          originalName = o.getString("n"),
          mimeType = o.optString("m", "video/mp4"),
          originalSize = o.optLong("s"),
          durationMs = o.optLong("d"),
          addedAt = o.optLong("t"),
        )
      }
    }.getOrDefault(emptyList())
  }

  private fun writeIndexLocked(context: Context, items: List<PrivateVideoItem>) {
    val arr = JSONArray()
    items.forEach {
      arr.put(
        JSONObject()
          .put("id", it.id)
          .put("f", it.storedFileName)
          .put("n", it.originalName)
          .put("m", it.mimeType)
          .put("s", it.originalSize)
          .put("d", it.durationMs)
          .put("t", it.addedAt),
      )
    }
    val plain = arr.toString().toByteArray(Charsets.UTF_8)
    val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val cipher = Cipher.getInstance("AES/CTR/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), IvParameterSpec(iv))
    val encrypted = cipher.doFinal(plain)
    val header = ByteBuffer.allocate(HEADER_SIZE)
      .put(MAGIC.toByteArray(Charsets.US_ASCII))
      .putShort(1)
      .put(iv)
      .putLong(plain.size.toLong())
      .array()
    val tmp = File(vaultDir(context), "$INDEX_FILE.tmp")
    val dst = File(vaultDir(context), INDEX_FILE)
    tmp.outputStream().use { out ->
      out.write(header)
      out.write(encrypted)
    }
    if (!tmp.renameTo(dst)) {
      tmp.copyTo(dst, overwrite = true)
      tmp.delete()
    }
  }

  /**
   * Streams [sourceUri] into a single encrypted `.mpvui` file in app-private storage.
   * Caller deletes the public source file only after this succeeds cleanly!
   */
  suspend fun importVideo(
    context: Context,
    sourceUri: Uri,
    originalName: String,
    mimeType: String,
    expectedSize: Long,
    durationMs: Long,
    onProgress: (Int) -> Unit,
  ): PrivateVideoItem = withContext(Dispatchers.IO) {
    val id = UUID.randomUUID().toString()
    val storedName = "${id.replace("-", "")}.mpvui"
    val dst = File(vaultDir(context), storedName)
    val tmp = File(vaultDir(context), "$storedName.part")
    val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val key = getOrCreateKey()
    val cipher = Cipher.getInstance("AES/CTR/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))

    var totalWritten = 0L
    try {
      context.contentResolver.openInputStream(sourceUri)?.use { input ->
        tmp.outputStream().use { out ->
          // Reserve 32-byte header; finalize exact size after copying.
          out.write(ByteArray(HEADER_SIZE))
          val buf = ByteArray(128 * 1024)
          while (true) {
            val read = input.read(buf)
            if (read < 0) break
            val enc = cipher.update(buf, 0, read)
            if (enc != null && enc.isNotEmpty()) out.write(enc)
            totalWritten += read
            if (expectedSize > 0) onProgress(((totalWritten * 100L) / expectedSize).toInt().coerceIn(0, 99))
          }
          val tail = cipher.doFinal()
          if (tail != null && tail.isNotEmpty()) out.write(tail)
        }
      } ?: error("Could not open source video")

      if (totalWritten <= 0L) error("Source video is empty")
      val header = ByteBuffer.allocate(HEADER_SIZE)
        .put(MAGIC.toByteArray(Charsets.US_ASCII))
        .putShort(1)
        .put(iv)
        .putLong(totalWritten)
        .array()
      RandomAccessFile(tmp, "rw").use { raf ->
        raf.seek(0)
        raf.write(header)
      }
      if (!tmp.renameTo(dst)) {
        tmp.copyTo(dst, overwrite = true)
        tmp.delete()
      }
      val item = PrivateVideoItem(
        id = id,
        storedFileName = storedName,
        originalName = originalName,
        mimeType = mimeType.ifBlank { "video/mp4" },
        originalSize = totalWritten,
        durationMs = durationMs,
        addedAt = System.currentTimeMillis(),
      )
      synchronized(lock) {
        val current = readIndexLocked(context)
        writeIndexLocked(context, listOf(item) + current)
      }
      onProgress(100)
      item
    } catch (t: Throwable) {
      runCatching { tmp.delete() }
      runCatching { dst.delete() }
      throw t
    }
  }

  /** Decrypts [item] back out to public Movies/ restoring its original name and extension. */
  suspend fun exportVideo(
    context: Context,
    item: PrivateVideoItem,
    onProgress: (Int) -> Unit,
  ): Boolean = withContext(Dispatchers.IO) {
    val src = File(vaultDir(context), item.storedFileName)
    if (!src.isFile) return@withContext false
    val key = getOrCreateKey()
    var outFile: File? = null
    var insertedUri: Uri? = null
    try {
      val header = ByteArray(HEADER_SIZE)
      RandomAccessFile(src, "r").use { it.readFully(header) }
      val iv = header.copyOfRange(8, 24)
      val cipher = Cipher.getInstance("AES/CTR/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))

      var written = 0L
      val outputStream: OutputStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
          put(MediaStore.Video.Media.DISPLAY_NAME, item.originalName)
          put(MediaStore.Video.Media.MIME_TYPE, item.mimeType)
          put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/")
          put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
          ?: error("Failed to create output file")
        insertedUri = uri
        context.contentResolver.openOutputStream(uri) ?: error("Failed to open output stream")
      } else {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES).apply { mkdirs() }
        val file = File(dir, item.originalName)
        outFile = file
        file.outputStream()
      }

      outputStream.use { out ->
        src.inputStream().use { input ->
          var skipped = 0L
          while (skipped < HEADER_SIZE) {
            val s = input.skip(HEADER_SIZE - skipped)
            if (s <= 0) break
            skipped += s
          }
          val buf = ByteArray(128 * 1024)
          while (true) {
            val n = input.read(buf)
            if (n < 0) break
            val dec = cipher.update(buf, 0, n)
            if (dec != null && dec.isNotEmpty()) out.write(dec)
            written += n
            if (item.originalSize > 0) {
              onProgress(((written * 100L) / item.originalSize).toInt().coerceIn(0, 99))
            }
          }
          val tail = cipher.doFinal()
          if (tail != null && tail.isNotEmpty()) out.write(tail)
        }
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && insertedUri != null) {
        val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        context.contentResolver.update(insertedUri, done, null, null)
      } else if (outFile != null) {
        MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf(item.mimeType), null)
      }
      deleteItem(context, item)
      onProgress(100)
      true
    } catch (t: Throwable) {
      insertedUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
      outFile?.let { runCatching { it.delete() } }
      throw t
    }
  }

  fun renameItem(context: Context, item: PrivateVideoItem, newName: String) {
    synchronized(lock) {
      val updated = readIndexLocked(context).map {
        if (it.id == item.id) it.copy(originalName = newName.trim().ifBlank { it.originalName }) else it
      }
      writeIndexLocked(context, updated)
    }
  }

  fun deleteItem(context: Context, item: PrivateVideoItem) {
    synchronized(lock) {
      runCatching { File(vaultDir(context), item.storedFileName).delete() }
      val updated = readIndexLocked(context).filterNot { it.id == item.id }
      writeIndexLocked(context, updated)
    }
  }

  /** Starts a loopback HTTP Range proxy that decrypts AES-CTR on the fly (seekable!). */
  fun startPlaybackProxy(context: Context, item: PrivateVideoItem): String {
    stopPlaybackProxy()
    val file = File(vaultDir(context), item.storedFileName)
    val proxy = DecryptRangeProxy(file, item.mimeType, getOrCreateKey())
    proxy.start()
    synchronized(lock) { activeProxy = proxy }
    return proxy.url
  }

  fun stopPlaybackProxy() {
    val p = synchronized(lock) {
      val cur = activeProxy
      activeProxy = null
      cur
    }
    runCatching { p?.stop() }
  }

  private class DecryptRangeProxy(
    private val file: File,
    private val mimeType: String,
    private val key: SecretKey,
  ) {
    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val ivBytes: ByteArray
    private val originalSize: Long

    init {
      val header = ByteArray(HEADER_SIZE)
      RandomAccessFile(file, "r").use { it.readFully(header) }
      ivBytes = header.copyOfRange(8, 24)
      originalSize = ByteBuffer.wrap(header, 24, 8).long
    }

    val url: String
      get() = "http://127.0.0.1:${server?.localPort ?: 0}/private"

    fun start() {
      val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
      server = s
      running.set(true)
      pool.execute {
        while (running.get() && !s.isClosed) {
          try {
            val client = s.accept()
            pool.execute { handle(client) }
          } catch (_: Throwable) {
            if (running.get()) break
          }
        }
      }
    }

    fun stop() {
      running.set(false)
      runCatching { server?.close() }
      server = null
      pool.shutdownNow()
    }

    private fun handle(client: Socket) {
      client.use { socket ->
        socket.tcpNoDelay = true
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        val reqLine = reader.readLine() ?: return
        val method = reqLine.substringBefore(' ').uppercase(Locale.ROOT)
        var range: String? = null
        while (true) {
          val line = reader.readLine() ?: break
          if (line.isEmpty()) break
          if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        var start = 0L
        var end = originalSize - 1
        var isRange = false
        if (!range.isNullOrBlank() && range.startsWith("bytes=")) {
          val spec = range.removePrefix("bytes=").substringBefore(',').trim()
          val dash = spec.indexOf('-')
          if (dash >= 0) {
            start = spec.substring(0, dash).trim().toLongOrNull() ?: 0L
            end = spec.substring(dash + 1).trim().toLongOrNull()?.coerceAtMost(originalSize - 1) ?: (originalSize - 1)
            isRange = true
          }
        }
        val out = socket.getOutputStream()
        val length = (end - start + 1).coerceAtLeast(0L)
        val headers = buildString {
          if (isRange) {
            append("HTTP/1.1 206 Partial Content\r\n")
            append("Content-Range: bytes $start-$end/$originalSize\r\n")
          } else {
            append("HTTP/1.1 200 OK\r\n")
          }
          append("Content-Type: $mimeType\r\n")
          append("Accept-Ranges: bytes\r\n")
          append("Content-Length: $length\r\n")
          append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray())
        out.flush()
        if (method == "HEAD" || length == 0L) return

        // Seek AES-CTR directly to the requested byte block.
        val blockIndex = start / 16L
        val blockOffset = (start % 16L).toInt()
        val counterIv = counterAdd(ivBytes, blockIndex)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(counterIv))

        val buf = ByteArray(64 * 1024)
        try {
          RandomAccessFile(file, "r").use { raf ->
            raf.seek(HEADER_SIZE + blockIndex * 16L)
            var remaining = length
            var skipFirst = blockOffset
            while (remaining > 0 && running.get()) {
              val toRead = minOf(buf.size.toLong(), remaining + skipFirst).toInt()
              val n = raf.read(buf, 0, toRead)
              if (n <= 0) break
              val dec = cipher.update(buf, 0, n) ?: continue
              val outOffset = skipFirst.coerceAtMost(dec.size)
              val outLen = (dec.size - outOffset).coerceAtMost(remaining.toInt())
              if (outLen > 0) {
                out.write(dec, outOffset, outLen)
                remaining -= outLen
              }
              skipFirst = 0
            }
          }
          out.flush()
        } catch (_: Throwable) {
          // Client closed socket on seek/stop.
        }
      }
    }

    private fun counterAdd(iv: ByteArray, blocks: Long): ByteArray {
      if (blocks == 0L) return iv
      val big = BigInteger(1, iv).add(BigInteger.valueOf(blocks))
      val raw = big.toByteArray()
      val out = ByteArray(16)
      val copyLen = minOf(16, raw.size)
      System.arraycopy(raw, raw.size - copyLen, out, 16 - copyLen, copyLen)
      return out
    }
  }
}
