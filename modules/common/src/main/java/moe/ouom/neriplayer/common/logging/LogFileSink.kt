package moe.ouom.neriplayer.common.logging

import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 有界队列加单一写盘协程。入队只拿一把短锁，磁盘变慢时丢最旧的记录并在文件里注明条数，
 * 不会反过来拖住播放线程。[drain] 可以在任意线程同步清空队列，崩溃前靠它落盘。
 */
internal class LogFileSink(
    private val scope: CoroutineScope,
    private val capacity: Int,
    private val batchDelayMs: Long = 0L,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val history: RecentLogBuffer? = null,
    private val onNewFile: () -> Unit = {}
) {
    private val queueLock = Any()
    private val writeLock = Any()
    private val queue = ArrayDeque<LogRecord>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var droppedCount = 0L
    private var accepting = true
    private var writerJob: Job? = null
    private var writeFailed = false

    @Volatile
    private var output: RollingLogFile? = null

    val activeFile: File?
        get() = output?.current

    /**
     * 打开前已经排队的记录会一并写入，启动最早期的日志不会丢。
     * 关闭过之后队列是空的，用 [history] 补上开启之前的内容，用户往往是先遇到问题才去开日志。
     */
    fun open(directory: File, baseName: String, header: () -> String) {
        synchronized(writeLock) {
            writeFailed = false
            output = RollingLogFile(directory, baseName, maxFileBytes, header)
        }
        synchronized(queueLock) {
            // 取历史和开始接收在同一把锁里完成，同时记录的日志不会漏掉，也不会写两遍
            if (!accepting && history != null) queue.addAll(history.snapshot())
            accepting = true
            if (writerJob?.isActive != true) {
                writerJob = scope.launch {
                    for (signal in wakeups) {
                        if (batchDelayMs > 0) delay(batchDelayMs)
                        drain()
                    }
                }
            }
        }
        wakeups.trySend(Unit)
    }

    /** 停止接收并写完已有内容 */
    fun close() {
        synchronized(queueLock) { accepting = false }
        drain()
        synchronized(queueLock) { queue.clear() }
        synchronized(writeLock) { output = null }
    }

    fun offer(record: LogRecord) = offerIf(record) { true }

    /** [wanted] 和入队在同一把锁里判断，正在清空日志时不会把刚判断过的旧记录再放回来 */
    fun offerIf(record: LogRecord, wanted: () -> Boolean) {
        synchronized(queueLock) {
            if (!wanted()) return
            if (record is LogEntry) history?.add(record)
            if (!accepting) return
            if (queue.size >= capacity) {
                queue.removeFirst()
                droppedCount += 1
            }
            queue.addLast(record)
        }
        if (output != null) wakeups.trySend(Unit)
    }

    fun drain() {
        synchronized(writeLock) {
            val target = output ?: return
            while (true) {
                val text = nextBatch() ?: return
                write(target, text)
            }
        }
    }

    /** 清空日志时丢掉尚未写盘的旧内容并截断当前文件 */
    fun truncate(): Boolean = synchronized(writeLock) {
        synchronized(queueLock) {
            queue.clear()
            history?.clear()
            droppedCount = 0
        }
        val file = activeFile ?: return true
        if (!file.exists()) return true
        runCatching { file.writeText("") }.isSuccess
    }

    /** 批次和单条都限长，空文件收下一批后也不会超过分段上限 */
    private fun nextBatch(): String? {
        val text = StringBuilder()
        var count = 0
        while (count < BATCH_SIZE && text.length < BATCH_CHARS) {
            val (record, dropped) = poll() ?: break
            if (dropped > 0) text.append("--- $dropped earlier entries dropped: log queue was full ---\n")
            text.append(renderBounded(record))
            count += 1
        }
        return if (count == 0) null else text.toString()
    }

    private fun poll(): Pair<LogRecord, Long>? = synchronized(queueLock) {
        val record = queue.removeFirstOrNull() ?: return null
        val dropped = droppedCount
        droppedCount = 0
        record to dropped
    }

    private fun renderBounded(record: LogRecord): String {
        val text = LogRedactor.redact(record.render())
        return if (text.length <= BATCH_CHARS) text else "${text.take(BATCH_CHARS)}… (${text.length} chars)\n"
    }

    private fun write(target: RollingLogFile, text: String) {
        try {
            target.append(text, onNewFile)
            writeFailed = false
        } catch (error: Exception) {
            // 系统日志采集会读到这一行，只报第一次，否则磁盘写满时会自我循环
            if (!writeFailed) Log.e(TAG, "Failed to write to log file", error)
            writeFailed = true
        }
    }

    companion object {
        private const val TAG = "NPLogger"
        private const val BATCH_SIZE = 256
        private const val BATCH_CHARS = 256 * 1024
        const val DEFAULT_MAX_FILE_BYTES = 4L * 1024 * 1024
    }
}

/** 进程即将退出时调用：写盘可能卡在慢存储上，只等到 [timeoutMs]，不拖住系统的崩溃处理 */
internal fun flushWithin(timeoutMs: Long, sinks: List<LogFileSink>) {
    val writer = Thread({ sinks.forEach { sink -> runCatching { sink.drain() } } }, "neri-log-flush")
    writer.isDaemon = true
    writer.start()
    writer.join(timeoutMs)
}
