package moe.ouom.neriplayer.core.startup.safemode

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.config.ConfigExportOptions
import moe.ouom.neriplayer.data.local.database.DatabaseVersionState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.checkVersion
import moe.ouom.neriplayer.mod.crash.ModCrashKind
import moe.ouom.neriplayer.mod.crash.ModCrashOutcome
import moe.ouom.neriplayer.mod.crash.ModCrashReport
import moe.ouom.neriplayer.mod.disableSuspectedMods as disableSuspectedModsOffline
import moe.ouom.neriplayer.mod.modsSuspectedIn
import moe.ouom.neriplayer.mod.settleModCrash
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.util.crash.CrashReportStore.CrashOrigin
import java.io.File

internal object SafeModeManager {
    private const val TAG = "SafeMode"

    @Volatile
    private var checkedDatabase: DatabaseVersionState? = null

    /** 上次崩溃了，却没能留下报告 */
    @Volatile
    private var crashedSilently = false

    fun shouldEnterSafeMode(context: Context): Boolean {
        val pending = SafeModeCrashReports(context).hasPendingReport()
        if (pending || crashedSilently) NPLogger.w(TAG, "Previous run crashed, starting in safe mode: report=$pending")
        return pending || crashedSilently || databaseProblem(context) != null
    }

    /**
     * 上次崩溃能确定是模组弄的时，停用那个模组照常启动，打开以后会有弹窗说明。说不准的仍然进安全模式
     *
     * 要在判断要不要进安全模式之前调用
     */
    fun settleModCrash(context: Context) {
        val report = CrashReportStore.readPendingCrashReport(context)
        val kind = when (report?.origin) {
            CrashOrigin.Jvm -> ModCrashKind.Kotlin
            CrashOrigin.Native -> ModCrashKind.Native
            else -> ModCrashKind.Other
        }
        try {
            val outcome = settleModCrash(context, report?.let { ModCrashReport(it.file.name, kind, it.previewContent) })
            crashedSilently = report == null && outcome == ModCrashOutcome.Open
            if (outcome != ModCrashOutcome.Settled) return
            NPLogger.w(TAG, "The previous crash was caused by a mod, starting normally without it")
            SafeModeCrashReports(context).clearPendingReport()
        } catch (error: RuntimeException) {
            // 这一步自己再出错的话，应用就真的打不开了
            NPLogger.e(TAG, "The mods behind the previous crash could not be found", error)
        }
    }

    /**
     * 数据由更新的应用写入或文件读不出来时，正常启动只会在开库时反复崩溃，留在安全模式里说明原因
     * 每个进程只查一次，避免界面重建时重复读盘
     */
    fun databaseProblem(context: Context, recheck: Boolean = false): DatabaseVersionState? {
        val state = checkedDatabase?.takeUnless { recheck }
            ?: NeriUserDataDatabase.checkVersion(context).also { found ->
                checkedDatabase = found
                if (found.isProblem()) NPLogger.e(TAG, "User database cannot be opened by this version: $found")
            }
        return state.takeIf { it.isProblem() }
    }

    private fun DatabaseVersionState.isProblem(): Boolean =
        this is DatabaseVersionState.NewerThanApp || this is DatabaseVersionState.Unreadable

    suspend fun readPendingCrashReport(context: Context): CrashReportStore.PendingCrashReport? {
        val reports = SafeModeCrashReports(context)
        return reports.readPendingReport() ?: databaseProblem(context)?.let { reports.describeDatabaseProblem(it) }
    }

    suspend fun readFullCrashReport(reportFile: File): String? {
        return SafeModeCrashReports.readFullReport(reportFile)
    }

    suspend fun exportCrashReport(
        context: Context,
        report: CrashReportStore.PendingCrashReport,
        destination: Uri
    ) {
        SafeModeCrashReports(context).exportReport(
            report = report,
            destination = destination
        )
    }

    suspend fun exportConfigBackup(
        context: Context,
        destination: Uri,
        options: ConfigExportOptions = ConfigExportOptions(),
        password: CharArray? = null
    ): Result<String> {
        return SafeModeDataExports(context).exportConfigBackup(destination, options, password)
    }

    suspend fun exportPlaylistBackup(context: Context, destination: Uri): Result<String> {
        return SafeModeDataExports(context).exportPlaylistBackup(destination)
    }

    fun generateConfigBackupFileName(context: Context): String {
        return SafeModeDataExports(context).generateConfigBackupFileName()
    }

    fun generatePlaylistBackupFileName(context: Context): String {
        return SafeModeDataExports(context).generatePlaylistBackupFileName()
    }

    suspend fun clearAllCookiesAndLoginOptions(context: Context) {
        SafeModeResetActions(context).clearAllCookiesAndLoginOptions()
        NPLogger.w(TAG, "All platform logins cleared from safe mode")
    }

    suspend fun disableAllMods(context: Context): Int {
        val disabled = SafeModeResetActions(context).disableAllMods()
        NPLogger.w(TAG, "Mods disabled from safe mode: $disabled")
        return disabled
    }

    /** [report] 为空表示那次没能留下报告 */
    suspend fun suspectedMods(context: Context, report: File?): List<String> =
        withContext(Dispatchers.IO) { modsSuspectedIn(context, report?.name.orEmpty()) }

    /** 返回停用了几个，一个也没停成时抛出 [java.io.IOException] */
    suspend fun disableSuspectedMods(context: Context): Int {
        val disabled = withContext(Dispatchers.IO) { disableSuspectedModsOffline(context) }
        NPLogger.w(TAG, "Mods in use during the crash disabled from safe mode: $disabled")
        return disabled
    }

    suspend fun resetAppSettings(context: Context) {
        SafeModeResetActions(context).resetAppSettings()
        NPLogger.w(TAG, "App settings reset from safe mode")
    }

    fun restoreNormalStartup(context: Context) {
        NPLogger.i(TAG, "Leaving safe mode")
        crashedSilently = false
        SafeModeCrashReports(context).clearPendingReport()
    }
}
