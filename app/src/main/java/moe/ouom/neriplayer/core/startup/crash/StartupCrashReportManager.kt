package moe.ouom.neriplayer.core.startup.crash

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.util.crash.AnrWatchdog
import moe.ouom.neriplayer.util.crash.CrashReportStore
import java.io.File

internal class StartupCrashReportManager(
    context: Context
) {
    private val appContext = context.applicationContext

    suspend fun readPendingReport(): CrashReportStore.PendingCrashReport? {
        AnrWatchdog.awaitPreviousAnrCapture()
        return withContext(Dispatchers.IO) {
            CrashReportStore.readPendingCrashReport(appContext)
        }.also { report ->
            if (report != null) NPLogger.w("StartupCrashReport", "Previous run crashed: origin=${report.origin}, file=${report.file.name}")
        }
    }

    suspend fun readFullReport(reportFile: File): String? {
        return withContext(Dispatchers.IO) {
            CrashReportStore.readFullCrashReport(reportFile)
        }
    }

    suspend fun exportReport(reportFile: File, destination: Uri) {
        withContext(Dispatchers.IO) {
            CrashReportStore.exportCrashReport(
                context = appContext,
                reportFile = reportFile,
                destination = destination
            )
        }
    }

    fun clearPendingReport() {
        CrashReportStore.clearPendingCrashReport(appContext)
    }
}
