package moe.ouom.neriplayer.core.startup.logging

import android.app.Application
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.UserDatabaseEvents
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.dataStore

private const val TAG = "DiagnosticLog"
private const val MAX_RETRY_SHIFT = 6

/** 存储暂时读不出时不能就此结束订阅，否则恢复后用户再开日志也不会生效 */
internal fun <T> Flow<T>.resubscribeOnFailure(source: String, baseDelayMs: Long = 1_000L): Flow<T> = retryWhen { error, attempt ->
    val delayMs = baseDelayMs shl attempt.coerceAtMost(MAX_RETRY_SHIFT.toLong()).toInt()
    NPLogger.w(TAG, "Failed to read $source, retrying in $delayMs ms: attempt=${attempt + 1}", error)
    delay(delayMs)
    true
}

/**
 * 日志开关跟着进程走，不依赖界面：车机、耳机按键、小组件和下载任务都可能只拉起服务，
 * 以前这些场景下一行日志都不会落盘。
 */
internal object DiagnosticLogCoordinator {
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
            val systemRecords = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) SystemProfilingRecorder(app) else null
            var settingsJob: Job? = null
            combine(settings.devModeEnabledFlow, settings.alwaysRecordLogsEnabledFlow, ::Pair)
                .distinctUntilChanged()
                .resubscribeOnFailure("log settings")
                .collect { (devMode, alwaysRecord) ->
                    StartupLogInitializer.sync(app, devModeEnabled = devMode, alwaysRecordLogsEnabled = alwaysRecord)
                    val recording = NPLogger.isFileLoggingEnabled
                    systemState.setEnabled(recording)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                        systemRecords?.record(SystemProfilingRecorder.wantedKinds(recording, devMode))
                    }
                    if (recording && settingsJob?.isActive != true) {
                        settingsJob = scope.launch { logSettings(app.dataStore.data.resubscribeOnFailure("settings")) }
                    } else if (!recording) {
                        settingsJob?.cancel()
                    }
                }
        }
    }
}
