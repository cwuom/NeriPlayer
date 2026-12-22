package moe.ouom.neriplayer.core.update.install

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.download.matches

internal interface AppUpdatePackageInstaller {
    suspend fun install(apk: File)
    suspend fun prepareApkIntent(apk: File, expected: AppUpdateDownload): Intent?
}

/** 首次安装由系统会话回调结果，中止后可让系统安装器直接打开校验过的 APK */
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

    override suspend fun prepareApkIntent(apk: File, expected: AppUpdateDownload): Intent? = withContext(Dispatchers.IO) {
        val manager = context.packageManager
        // 打开文件时没有会话的 setAppPackageName 约束，需要自行核对包名
        val verified = try {
            expected.matches(apk) && manager.getPackageArchiveInfo(apk.path, 0)?.packageName == context.packageName
        } catch (error: IOException) {
            throw AppUpdateException(AppUpdateError.Verification, error.message, error)
        }
        if (!verified) throw AppUpdateException(AppUpdateError.Verification)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        // 预装的通用文件查看器也可能匹配 APK
        val handler = manager.queryIntentActivities(intent, flags).firstOrNull {
            manager.checkPermission(Manifest.permission.INSTALL_PACKAGES, it.activityInfo.packageName) ==
                PackageManager.PERMISSION_GRANTED
        } ?: return@withContext null
        NPLogger.i("AppUpdate", "重试时交给系统安装器打开 APK: ${handler.activityInfo.packageName}")
        intent.setPackage(handler.activityInfo.packageName)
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
