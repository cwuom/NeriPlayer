package moe.ouom.neriplayer.util.crash

import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.FileOutputStream

internal object CrashReportStore {

    private const val PENDING_STARTUP_CRASH_FLAG = "pending_startup_crash.flag"
    private const val PREVIEW_MAX_BYTES = 64 * 1024

    enum class CrashOrigin {
        Jvm,
        Native,
        Anr,
        Unknown
    }

    data class PendingCrashReport(
        val origin: CrashOrigin,
        val file: File,
        val previewContent: String,
        val previewTruncated: Boolean
    )

    // 崩溃处理线程与后台 ANR 捕获会并发读写标记：先到的崩溃不能被后写的 ANR 覆盖，
    // 写到一半的标记也不能被检查方当成无效标记删掉
    internal val pendingMarkerLock = Any()

    fun markPendingCrash(context: Context, logFile: File, origin: CrashOrigin) = synchronized(pendingMarkerLock) {
        writePendingMarker(context, logFile, origin)
    }

    /** @return 已有待处理报告时不写入并返回 false */
    fun markPendingCrashIfAbsent(context: Context, logFile: File, origin: CrashOrigin): Boolean =
        synchronized(pendingMarkerLock) {
            if (hasValidPendingMarker(context)) return@synchronized false
            writePendingMarker(context, logFile, origin)
            true
        }

    private fun writePendingMarker(context: Context, logFile: File, origin: CrashOrigin) {
        runCatching {
            val crashDir = ExceptionHandler.resolveCrashDirectory(context) ?: return
            val flagFile = File(crashDir, PENDING_STARTUP_CRASH_FLAG)
            FileOutputStream(flagFile, false).use { outputStream ->
                outputStream.write("${origin.name.lowercase()}\n${logFile.name}".toByteArray(Charsets.UTF_8))
                outputStream.fd.sync()
            }
        }.onFailure { error ->
            NPLogger.e("CrashReportStore", "Failed to mark pending crash report", error)
        }
    }

    fun readPendingCrashReport(context: Context): PendingCrashReport? =
        synchronized(pendingMarkerLock) { readPendingMarker(context) }

    private fun readPendingMarker(context: Context): PendingCrashReport? {
        val crashDir = ExceptionHandler.resolveCrashDirectory(context) ?: return null
        val flagFile = File(crashDir, PENDING_STARTUP_CRASH_FLAG)
        if (!flagFile.exists() || !flagFile.isFile()) {
            return null
        }

        return runCatching {
            val lines = flagFile.readLines()
            if (lines.size < 2) {
                deletePendingMarker(context)
                return null
            }

            val origin = when (lines.firstOrNull()?.trim()?.lowercase()) {
                "jvm" -> CrashOrigin.Jvm
                "native" -> CrashOrigin.Native
                "anr" -> CrashOrigin.Anr
                else -> CrashOrigin.Unknown
            }
            val logFileName = lines.getOrNull(1)?.trim().orEmpty()
            if (logFileName.isEmpty()) {
                deletePendingMarker(context)
                return null
            }

            val logFile = File(crashDir, logFileName)
            if (!logFile.exists() || !logFile.isFile()) {
                deletePendingMarker(context)
                return null
            }

            PendingCrashReport(
                origin = origin,
                file = logFile,
                previewContent = logFile.head(PREVIEW_MAX_BYTES).toString(Charsets.UTF_8),
                previewTruncated = logFile.length() > PREVIEW_MAX_BYTES
            )
        }.onFailure { error ->
            NPLogger.e("CrashReportStore", "Failed to read pending crash report", error)
        }.getOrNull()
    }

    /** 启动时就要读，日志可能很大，所以只读开头这么多 */
    private fun File.head(limit: Int): ByteArray {
        val bytes = ByteArray(limit)
        var size = 0
        inputStream().use { input ->
            while (size < limit) {
                val read = input.read(bytes, size, limit - size)
                if (read < 0) break
                size += read
            }
        }
        return bytes.copyOf(size)
    }

    /** 待处理的那次崩溃是什么时候发生的。日志之后还可能被追加，标记只在崩溃时写 */
    fun pendingSince(context: Context): Long =
        ExceptionHandler.resolveCrashDirectory(context)?.let { File(it, PENDING_STARTUP_CRASH_FLAG).lastModified() } ?: 0L

    fun hasPendingCrashReport(context: Context): Boolean =
        synchronized(pendingMarkerLock) { hasValidPendingMarker(context) }

    private fun hasValidPendingMarker(context: Context): Boolean {
        val crashDir = ExceptionHandler.resolveCrashDirectory(context) ?: return false
        val flagFile = File(crashDir, PENDING_STARTUP_CRASH_FLAG)
        if (!flagFile.exists() || !flagFile.isFile()) {
            return false
        }

        return runCatching {
            val lines = flagFile.readLines()
            val logFileName = lines.getOrNull(1)?.trim().orEmpty()
            if (logFileName.isEmpty()) {
                deletePendingMarker(context)
                return@runCatching false
            }

            val logFile = File(crashDir, logFileName)
            val isValid = logFile.exists() && logFile.isFile
            if (!isValid) {
                deletePendingMarker(context)
            }
            isValid
        }.onFailure { error ->
            NPLogger.e("CrashReportStore", "Failed to check pending crash report", error)
        }.getOrDefault(false)
    }

    fun readFullCrashReport(reportFile: File): String? {
        return runCatching {
            if (!reportFile.exists() || !reportFile.isFile()) {
                return null
            }
            reportFile.readText(Charsets.UTF_8)
        }.onFailure { error ->
            NPLogger.e("CrashReportStore", "Failed to read full crash report", error)
        }.getOrNull()
    }

    fun exportCrashReport(context: Context, reportFile: File, destination: Uri) {
        context.contentResolver.openOutputStream(destination)?.use { outputStream ->
            reportFile.inputStream().use { inputStream ->
                inputStream.copyTo(outputStream)
            }
        } ?: error("Cannot open SAF output stream")
    }

    /** 报告没能存成文件时，导出内存里的内容 */
    fun exportCrashReport(context: Context, report: PendingCrashReport, destination: Uri) {
        if (report.file.isFile) return exportCrashReport(context, report.file, destination)
        context.contentResolver.openOutputStream(destination)?.use { outputStream ->
            outputStream.write(report.previewContent.toByteArray(Charsets.UTF_8))
        } ?: error("Cannot open SAF output stream")
    }

    fun clearPendingCrashReport(context: Context) = synchronized(pendingMarkerLock) {
        deletePendingMarker(context)
    }

    private fun deletePendingMarker(context: Context) {
        runCatching {
            val crashDir = ExceptionHandler.resolveCrashDirectory(context) ?: return
            val flagFile = File(crashDir, PENDING_STARTUP_CRASH_FLAG)
            if (flagFile.exists()) {
                flagFile.delete()
            }
        }.onFailure { error ->
            NPLogger.e("CrashReportStore", "Failed to clear pending crash report", error)
        }
    }
}
