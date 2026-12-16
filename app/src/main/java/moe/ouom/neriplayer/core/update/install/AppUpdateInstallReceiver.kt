package moe.ouom.neriplayer.core.update.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateManager

/**
 * PackageInstaller 会话回调。接收器未导出，只有系统经本应用的显式 PendingIntent 才能投递，
 * 所以确认页 Intent 来自系统安装器
 */
class AppUpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirmation = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            null
        }
        if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            NPLogger.w("AppUpdate", "系统安装器返回失败: status=$status, conflictPackage=${intent.getStringExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME)}")
        }
        AppUpdateManager.get(context).onInstallStatus(
            status = status.toInstallStatus(),
            message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            confirmation = confirmation
        )
    }

    private fun Int.toInstallStatus(): AppUpdateInstallStatus = when (this) {
        PackageInstaller.STATUS_PENDING_USER_ACTION -> AppUpdateInstallStatus.PendingUserAction
        PackageInstaller.STATUS_SUCCESS -> AppUpdateInstallStatus.Success
        PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdateInstallStatus.Aborted
        else -> AppUpdateInstallStatus.Failed
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "moe.ouom.neriplayer.action.APP_UPDATE_INSTALL_STATUS"
    }
}

internal enum class AppUpdateInstallStatus { PendingUserAction, Success, Aborted, Failed }
