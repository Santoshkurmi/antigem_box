package ai.antigem.box.xposed

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

data class XposedLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: Int,
    val tag: String,
    val message: String,
)

/**
 * In-process log bus for both Legacy Xposed API 82 (`XposedBridge.log`) and Modern `libxposed`
 * (`XposedInterface.log`), plus internal engine diagnostics.
 */
object XposedLogBus {
    private const val MAX_ENTRIES = 500
    private val seq = AtomicLong(0L)
    private val buffer = ArrayDeque<XposedLogEntry>(MAX_ENTRIES)
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(XposedLogEntry) -> Unit>()

    private val _logs = MutableStateFlow<List<XposedLogEntry>>(emptyList())
    val logs: StateFlow<List<XposedLogEntry>> = _logs.asStateFlow()

    @JvmStatic
    fun log(level: Int, tag: String, message: String, throwable: Throwable? = null) {
        val fullMessage = if (throwable != null) {
            "$message\n${Log.getStackTraceString(throwable)}"
        } else {
            message
        }
        Log.println(level.coerceIn(Log.VERBOSE, Log.ASSERT), tag, fullMessage)
        val entry = XposedLogEntry(
            id = seq.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = fullMessage,
        )
        val snapshot: List<XposedLogEntry>
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
            buffer.addLast(entry)
            snapshot = buffer.toList()
        }
        _logs.value = snapshot
        for (listener in listeners) {
            runCatching { listener(entry) }
        }
    }

    @JvmStatic
    fun info(tag: String, message: String) = log(Log.INFO, tag, message)

    @JvmStatic
    fun warn(tag: String, message: String, t: Throwable? = null) = log(Log.WARN, tag, message, t)

    @JvmStatic
    fun error(tag: String, message: String, t: Throwable? = null) = log(Log.ERROR, tag, message, t)

    fun addListener(listener: (XposedLogEntry) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (XposedLogEntry) -> Unit) {
        listeners.remove(listener)
    }

    fun clear() {
        synchronized(lock) { buffer.clear() }
        _logs.value = emptyList()
    }
}
