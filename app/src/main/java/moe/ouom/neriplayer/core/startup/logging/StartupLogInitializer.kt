package moe.ouom.neriplayer.core.startup.logging

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger

internal object StartupLogInitializer {
    fun shouldEnableFileLogging(
        devModeEnabled: Boolean,
        alwaysRecordLogsEnabled: Boolean
    ): Boolean {
        return devModeEnabled || alwaysRecordLogsEnabled
    }

    /** 「始终记录日志」只管应用自己的日志，系统日志量大得多，跟随调试模式 */
    fun sync(
        context: Context,
        devModeEnabled: Boolean,
        alwaysRecordLogsEnabled: Boolean
    ) {
        NPLogger.init(
            context = context,
            enableFileLogging = shouldEnableFileLogging(
                devModeEnabled = devModeEnabled,
                alwaysRecordLogsEnabled = alwaysRecordLogsEnabled
            )
        )
        NPLogger.setSystemLogCaptureEnabled(context, devModeEnabled)
    }
}
