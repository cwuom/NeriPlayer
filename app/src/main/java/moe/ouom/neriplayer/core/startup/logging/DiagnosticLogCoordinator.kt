package moe.ouom.neriplayer.core.startup.logging

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.UserDatabaseEvents
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.dataStore

/**
 * 日志开关跟着进程走，不依赖界面：车机、耳机按键、小组件和下载任务都可能只拉起服务，
 * 以前这些场景下一行日志都不会落盘。
 */
internal object DiagnosticLogCoordinator {
    private const val TAG = "DiagnosticLog"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(app: Application) {
        NPLogger.setFileHeader { buildDiagnosticHeader(app) }
        AppLifecycleLogger.register(app)
        UserDatabaseEvents.bind { message, error ->
            if (error == null) NPLogger.i("UserDatabase", message) else NPLogger.e("UserDatabase", message, error)
        }
        scope.launch {
            val settings = SettingsRepository(app)
            val systemState = SystemStateLogger(app)
            var settingsJob: Job? = null
            combine(settings.devModeEnabledFlow, settings.alwaysRecordLogsEnabledFlow, ::Pair)
                .distinctUntilChanged()
                .catch { error -> NPLogger.e(TAG, "Failed to read log settings, file logging stays as is", error) }
                .collect { (devMode, alwaysRecord) ->
                    StartupLogInitializer.sync(app, devModeEnabled = devMode, alwaysRecordLogsEnabled = alwaysRecord)
                    val recording = NPLogger.isFileLoggingEnabled
                    systemState.setEnabled(recording)
                    if (recording && settingsJob?.isActive != true) {
                        settingsJob = scope.launch { logSettings(app.dataStore.data.catch { NPLogger.e(TAG, "Failed to read settings", it) }) }
                    } else if (!recording) {
                        settingsJob?.cancel()
                    }
                }
        }
    }
}
