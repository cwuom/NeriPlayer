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
     * 关闭过之后队列是空的，[backlog] 用来补上开启之前的内容，用户往往是先遇到问题才去开日志。
     */
    fun open(directory: File, baseName: String, backlog: List<LogRecord> = emptyList(), header: () -> String) {
        synchronized(writeLock) {
            writeFailed = false
            output = RollingLogFile(directory, baseName, maxFileBytes, header)
        }
        synchronized(queueLock) {
            if (!accepting) queue.addAll(backlog)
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

    fun offer(record: LogRecord) {
        synchronized(queueLock) {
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
            droppedCount = 0
        }
        val file = activeFile ?: return true
        if (!file.exists()) return true
        runCatching { file.writeText("") }.isSuccess
    }

    private fun nextBatch(): String? {
        val (records, dropped) = synchronized(queueLock) {
            if (queue.isEmpty()) return null
            val batch = ArrayList<LogRecord>(minOf(queue.size, BATCH_SIZE))
            while (batch.size < BATCH_SIZE) batch += queue.removeFirstOrNull() ?: break
            (batch to droppedCount).also { droppedCount = 0 }
        }
        return buildString {
            if (dropped > 0) append("--- $dropped earlier entries dropped: log queue was full ---\n")
            records.forEach { append(LogRedactor.redact(it.render())) }
        }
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
        const val DEFAULT_MAX_FILE_BYTES = 4L * 1024 * 1024
    }
}
