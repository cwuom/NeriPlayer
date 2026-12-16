package moe.ouom.neriplayer.core.startup.logging

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.util.Locale
import java.util.TimeZone
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.util.platform.isIgnoringBatteryOptimizationsCompat

private const val BYTES_PER_MB = 1024L * 1024

/** 每份日志开头的环境信息，用户常常只发来一份文件，版本和机型必须能从文件里看出来 */
internal fun buildDiagnosticHeader(app: Application): String = buildString {
    appendLine("=== NeriPlayer Diagnostic Log ===")
    appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}) build=${BuildConfig.BUILD_UUID}")
    appendLine("Process: ${Application.getProcessName()} pid=${Process.myPid()} uptimeMs=${processUptimeMs()}")
    appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) patch=${Build.VERSION.SECURITY_PATCH}")
    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}/${Build.PRODUCT}) rom=${Build.DISPLAY}")
    appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
    appendLine("Locale: ${Locale.getDefault().toLanguageTag()} timeZone=${TimeZone.getDefault().id}")
    appendLine("Memory: ${runCatching { describeMemory(app) }.getOrElse { it.toString() }}")
    appendLine("Power: ${runCatching { describePower(app) }.getOrElse { it.toString() }}")
    appendLine("=================================")
}

private fun processUptimeMs(): Long = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

internal fun describeMemory(context: Context): String {
    val manager = context.getSystemService(ActivityManager::class.java) ?: return "unavailable"
    val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    val runtime = Runtime.getRuntime()
    val heapUsed = runtime.totalMemory() - runtime.freeMemory()
    return "available=${info.availMem / BYTES_PER_MB}MB/${info.totalMem / BYTES_PER_MB}MB, low=${info.lowMemory}, " +
        "heap=${heapUsed / BYTES_PER_MB}MB/${runtime.maxMemory() / BYTES_PER_MB}MB"
}

internal fun describePower(context: Context): String {
    val power = context.getSystemService(PowerManager::class.java) ?: return "unavailable"
    return "powerSave=${power.isPowerSaveMode}, idle=${power.isDeviceIdleMode}, interactive=${power.isInteractive}, " +
        "batteryUnrestricted=${context.isIgnoringBatteryOptimizationsCompat()}"
}
