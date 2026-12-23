package moe.ouom.neriplayer.core.startup.safemode

import android.content.Context
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.data.local.database.DatabaseVersionState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.util.crash.AnrWatchdog
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.mod.forgetModCrash
import java.io.File

internal class SafeModeCrashReports(
    context: Context
) {
    private val appContext = context.applicationContext

    companion object {
        suspend fun readFullReport(reportFile: File): String? {
            return withContext(Dispatchers.IO) {
                CrashReportStore.readFullCrashReport(reportFile)
            }
        }
    }

    fun hasPendingReport(): Boolean {
        return CrashReportStore.hasPendingCrashReport(appContext)
    }

    suspend fun readPendingReport(): CrashReportStore.PendingCrashReport? {
        AnrWatchdog.awaitPreviousAnrCapture()
        return withContext(Dispatchers.IO) {
            CrashReportStore.readPendingCrashReport(appContext)
        }
    }

    /** 数据库打不开时应用没有崩溃，也就没有报告；补写一份，用户才有东西可以导出反馈 */
    suspend fun describeDatabaseProblem(problem: DatabaseVersionState): CrashReportStore.PendingCrashReport =
        withContext(Dispatchers.IO) {
            val content = databaseProblemReport(problem)
            // 名字固定，反复进入安全模式也只留一份
            val file = File(ExceptionHandler.resolveCrashDirectory(appContext) ?: appContext.cacheDir, "database_problem.txt")
            runCatching { file.writeText(content) }.onFailure { error ->
                NPLogger.w("SafeMode", "Database problem report could not be written", error)
                // 空间不足时可能只写了一半，删掉后复制和导出都用内存里的完整内容
                file.delete()
            }
            CrashReportStore.PendingCrashReport(CrashReportStore.CrashOrigin.Unknown, file, content, previewTruncated = false)
        }

    private fun databaseProblemReport(problem: DatabaseVersionState): String = buildString {
        val file = appContext.getDatabasePath(NeriUserDataDatabase.DATABASE_NAME)
        appendLine("=== Database Report ===")
        appendLine("App Version: ${BuildConfig.VERSION_NAME}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Database: ${file.length()} bytes, readable=${file.canRead()}, free=${file.usableSpace} bytes")
        when (problem) {
            is DatabaseVersionState.NewerThanApp -> appendLine("Version: ${problem.found}, supported: ${problem.supported}")
            is DatabaseVersionState.Unreadable -> appendLine(problem.cause.stackTraceToString())
            else -> appendLine("State: $problem")
        }
    }

    suspend fun readFullReport(reportFile: File): String? {
        return SafeModeCrashReports.readFullReport(reportFile)
    }

    suspend fun exportReport(report: CrashReportStore.PendingCrashReport, destination: Uri) {
        withContext(Dispatchers.IO) {
            CrashReportStore.exportCrashReport(
                context = appContext,
                report = report,
                destination = destination
            )
        }
    }

    /** 只在模组系统启动以前调用，运行起来以后那份记录说的就是这一次了 */
    fun clearPendingReport() {
        CrashReportStore.clearPendingCrashReport(appContext)
        forgetModCrash(appContext)
    }
}
