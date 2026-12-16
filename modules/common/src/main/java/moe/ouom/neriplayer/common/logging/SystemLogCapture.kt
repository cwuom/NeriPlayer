package moe.ouom.neriplayer.common.logging

import android.util.Log
import java.io.IOException

/**
 * 持续读取 logcat，把系统框架、解码器、Native 库和第三方库在本应用进程里打的日志一起落盘
 *
 * 没有 READ_LOGS 时系统只返回本应用 UID 的日志，不会弹授权也读不到其它应用。启动时先回读缓冲区里
 * 已有的内容，上一个进程 Native 崩溃或被杀前的最后几行也能拿到。
 */
internal class SystemLogCapture(
    private val onLine: (String) -> Unit,
    private val startProcess: (List<String>) -> Process = { command ->
        ProcessBuilder(command).redirectErrorStream(true).start()
    },
    private val sleep: (Long) -> Unit = Thread::sleep
) {
    private class Session {
        @Volatile var stopped = false
        @Volatile var process: Process? = null

        fun stop() {
            stopped = true
            process?.destroy()
        }
    }

    private var session: Session? = null

    /** 用户清空日志的时间；系统缓冲区里更早的内容不再写回，否则清理后旧记录会重新出现 */
    @Volatile
    var ignoreBefore: String? = null

    val isRunning: Boolean
        @Synchronized get() = session?.stopped == false

    @Synchronized
    fun start() {
        if (session?.stopped == false) return
        val started = Session()
        session = started
        Thread({ run(started) }, "neri-logcat").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    @Synchronized
    fun stop() {
        session?.stop()
        session = null
    }

    private fun run(session: Session) {
        var resumeFrom: String? = null
        var emptyRuns = 0
        while (!session.stopped) {
            var received = false
            try {
                readUntilClosed(session, resumeFrom) { line ->
                    // 报错文本和续读时重复的最后一行都不算新日志，否则被系统拒绝的设备会一直重试
                    val timestamp = logcatTimestamp(line)
                    if (timestamp != null && timestamp != resumeFrom) {
                        received = true
                        resumeFrom = timestamp
                    }
                }
            } catch (error: IOException) {
                // destroy 会让读取抛错，主动停止时不算失败
                if (!session.stopped) Log.w(TAG, "logcat capture interrupted", error)
            } catch (error: InterruptedException) {
                Log.w(TAG, "logcat capture thread interrupted", error)
                session.stop()
            }
            if (session.stopped) return
            // 读得太慢时 logd 会断开连接，接着上次的时间继续；一直没有输出说明这台设备不提供日志
            emptyRuns = if (received) 0 else emptyRuns + 1
            if (emptyRuns >= MAX_EMPTY_RUNS) {
                onLine("--- system log capture stopped: logcat returned nothing $emptyRuns times ---")
                session.stop()
                return
            }
            onLine("--- logcat disconnected, reconnecting (attempt ${emptyRuns + 1}) ---")
            sleep(RETRY_DELAY_MS shl emptyRuns)
        }
    }

    private fun readUntilClosed(session: Session, resumeFrom: String?, onReceived: (String) -> Unit) {
        val process = startProcess(logcatCommand(resumeFrom))
        session.process = process
        try {
            // stop 可能早于上面的赋值，不补查会一直阻塞在读取上，留下没人回收的子进程
            if (session.stopped) return
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (session.stopped) break
                    onReceived(line)
                    if (!isCleared(line)) onLine(line)
                }
            }
        } finally {
            process.destroy()
            session.process = null
        }
    }

    private fun isCleared(line: String): Boolean {
        val clearedAt = ignoreBefore ?: return false
        val timestamp = logcatTimestamp(line) ?: return false
        return timestamp < clearedAt
    }

    internal companion object {
        private const val TAG = "SystemLogCapture"
        const val BACKFILL_LINES = 3_000
        const val MAX_EMPTY_RUNS = 5
        const val RETRY_DELAY_MS = 1_000L
        private const val TIMESTAMP_LENGTH = 23
        private val timestampPattern = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}""")

        fun logcatCommand(resumeFrom: String?): List<String> = listOf(
            "logcat", "-v", "threadtime", "-v", "year",
            "-b", "main", "-b", "system", "-b", "crash",
            "-T", resumeFrom ?: BACKFILL_LINES.toString()
        )

        fun logcatTimestamp(line: String): String? =
            line.take(TIMESTAMP_LENGTH).takeIf(timestampPattern::matches)
    }
}
