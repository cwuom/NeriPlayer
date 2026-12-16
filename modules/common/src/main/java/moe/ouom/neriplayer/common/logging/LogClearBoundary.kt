package moe.ouom.neriplayer.common.logging

import java.io.File
import java.io.IOException

/**
 * 记住用户上次清空日志的时间。系统缓冲区里更早的内容不再写回，否则清理后旧记录会重新出现。
 * 重启进程后仍要生效，所以同时落到文件；本进程内以内存为准，写文件失败也不会退回旧边界。
 */
internal class LogClearBoundary(private val nowMs: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var clearedAt: String? = null

    fun restore(marker: File) {
        if (clearedAt != null || !marker.isFile) return
        clearedAt = runCatching { marker.readText() }.getOrNull()?.let { SystemLogCapture.logcatTimestamp(it) }
    }

    /** @return 是否已落盘；没落盘时重启后边界会丢失，清理不能算完全成功 */
    fun mark(marker: File): Boolean {
        val now = formatDiagnosticTime(nowMs())
        clearedAt = now
        return try {
            marker.writeText(now)
            true
        } catch (_: IOException) {
            false
        }
    }

    /**
     * 系统时间被调回过去后，新日志的时间也会早于清理时间。边界落在将来就说明发生了回拨，
     * 这时只丢掉时间同样在将来的旧记录。
     */
    fun covers(line: String): Boolean {
        val boundary = clearedAt ?: return false
        val timestamp = SystemLogCapture.logcatTimestamp(line) ?: return false
        if (timestamp >= boundary) return false
        val now = formatDiagnosticTime(nowMs())
        return boundary <= now || timestamp > now
    }
}
