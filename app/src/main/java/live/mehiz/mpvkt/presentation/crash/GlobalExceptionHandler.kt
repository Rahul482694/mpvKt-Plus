package live.mehiz.mpvkt.presentation.crash

import android.content.Context
import android.content.Intent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

class GlobalExceptionHandler(private val context: Context, private val activity: Class<*>) :
  Thread.UncaughtExceptionHandler {

  private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
  private val handling = AtomicBoolean(false)

  override fun uncaughtException(t: Thread, e: Throwable) {
    if (!handling.compareAndSet(false, true)) {
      defaultHandler?.uncaughtException(t, e)
      return
    }
    try {
      val trace = e.stackTraceToString()
      val safeTrace = if (trace.length > MAX_TRACE_CHARS) {
        trace.take(MAX_TRACE_CHARS) + "\n… (truncated)"
      } else {
        trace
      }
      val intent = Intent(context, activity).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        putExtra("exception", safeTrace)
      }
      context.startActivity(intent)
      exitProcess(1)
    } catch (_: Throwable) {
      defaultHandler?.uncaughtException(t, e) ?: exitProcess(1)
    }
  }

  private companion object {
    const val MAX_TRACE_CHARS = 65_536
  }
}
