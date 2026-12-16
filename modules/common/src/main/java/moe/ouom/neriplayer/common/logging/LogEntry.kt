package moe.ouom.neriplayer.common.logging

import android.os.Process
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 写入日志文件的一行或多行文本，渲染放到写盘线程，调用线程只负责入队 */
internal fun interface LogRecord {
    fun render(): String
}

/** 时间、线程在记录时取值，写盘排队再久也不会改变先后关系 */
internal data class LogEntry(
    val timestampMs: Long,
    val pid: Int,
    val tid: Int,
    val thread: String,
    val level: Int,
    val tag: String,
    val message: String,
    val throwable: Throwable?
) : LogRecord {

    override fun render(): String = buildString {
        append(formatDiagnosticTime(timestampMs))
        append(" [").append(pid).append('/').append(tid).append(' ').append(thread).append("] ")
        append(levelChar(level)).append('/').append(tag).append(": ").append(message).append('\n')
        throwable?.let { append(Log.getStackTraceString(it)).append('\n') }
    }

    /** 常驻内存的副本不持有异常对象，也不保留整段 JSON */
    fun compact(): LogEntry {
        val summary = throwable?.let { "$message | ${it.describeCauseChain()}" } ?: message
        if (throwable == null && summary.length <= COMPACT_MESSAGE_LIMIT) return this
        val text = if (summary.length <= COMPACT_MESSAGE_LIMIT) {
            summary
        } else {
            summary.take(COMPACT_MESSAGE_LIMIT) + "… (${summary.length} chars)"
        }
        return copy(message = text, throwable = null)
    }

    companion object {
        const val COMPACT_MESSAGE_LIMIT = 1_000

        fun now(level: Int, tag: String, message: String, throwable: Throwable?): LogEntry = LogEntry(
            timestampMs = System.currentTimeMillis(),
            pid = Process.myPid(),
            tid = Process.myTid(),
            thread = Thread.currentThread().name,
            level = level,
            tag = tag,
            message = message,
            throwable = throwable
        )
    }
}

private const val MAX_CAUSE_DEPTH = 5

/** 只留类型、消息和抛出位置，足够定位又不展开整段堆栈 */
fun Throwable.describeCauseChain(): String {
    val parts = ArrayList<String>(MAX_CAUSE_DEPTH)
    var current: Throwable? = this
    while (current != null && parts.size < MAX_CAUSE_DEPTH) {
        val origin = current.stackTrace.firstOrNull()?.let { " @${it.fileName ?: it.className}:${it.lineNumber}" }.orEmpty()
        parts += "${current.javaClass.simpleName}(${current.message.orEmpty()})$origin"
        current = current.cause?.takeIf { it !== current }
    }
    return parts.joinToString(" <- ")
}

internal fun levelChar(level: Int): Char = when (level) {
    Log.VERBOSE -> 'V'
    Log.DEBUG -> 'D'
    Log.INFO -> 'I'
    Log.WARN -> 'W'
    Log.ERROR -> 'E'
    else -> 'U'
}

private val timestampFormatter = ThreadLocal.withInitial {
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
}

fun formatDiagnosticTime(timestampMs: Long): String =
    checkNotNull(timestampFormatter.get()).format(Date(timestampMs))
