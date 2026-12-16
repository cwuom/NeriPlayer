package moe.ouom.neriplayer.core.update.install

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException

internal fun interface AppUpdatePackageInstaller {
    suspend fun install(apk: File)
}

/**
 * Hands the verified APK to the system through a PackageInstaller session.
 * The system always shows its own confirmation; the result arrives in [AppUpdateInstallReceiver].
 */
internal class AppUpdateInstaller(private val context: Context) : AppUpdatePackageInstaller {

    override suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            // 安装包名不一致时系统直接拒绝，避免误装其它应用
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val sessionId = try {
            installer.createSession(params)
        } catch (error: IOException) {
            throw AppUpdateException(AppUpdateError.Install, error.message, error)
        }
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite(SESSION_APK_NAME, 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                session.commit(statusReceiver(sessionId).intentSender)
                NPLogger.i("AppUpdate", "安装会话已提交: sessionId=$sessionId, size=${apk.length()}")
            }
        } catch (error: IOException) {
            installer.abandonSession(sessionId)
            throw AppUpdateException(AppUpdateError.Install, error.message, error)
        } catch (error: SecurityException) {
            installer.abandonSession(sessionId)
            throw AppUpdateException(AppUpdateError.Install, error.message, error)
        }
    }

    private fun statusReceiver(sessionId: Int): PendingIntent {
        val intent = Intent(context, AppUpdateInstallReceiver::class.java)
            .setAction(AppUpdateInstallReceiver.ACTION_INSTALL_STATUS)
            .setPackage(context.packageName)
        // 系统要往回调里填安装状态，所以必须可变；显式组件保证只能投递给自己的接收器
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, sessionId, intent, flags)
    }

    private companion object {
        const val SESSION_APK_NAME = "base.apk"
    }
}
