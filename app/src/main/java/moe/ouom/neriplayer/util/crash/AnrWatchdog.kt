package moe.ouom.neriplayer.util.crash

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.edit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.startup.AppStartupWorkGate
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import moe.ouom.neriplayer.R as AppR

internal object AnrWatchdog {
    private const val TAG = "AnrWatchdog"
    private const val STATE_PREFS = "anr_report_state"
    private const val LAST_CAPTURED_EXIT_KEY = "last_captured_exit"
    private const val TEST_ANR_BLOCK_MS = 16_000L
    private const val MAX_EXIT_TRACE_BYTES = 1024 * 1024
    // 启动门最多等 3 秒，再给最多 1MB 的 trace 拷贝留出余量
    private const val PREVIOUS_ANR_CAPTURE_WAIT_MS = 10_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val previousAnrCapture = StartupCaptureGate()

    /**
     * 上次 ANR 的 trace 可能要拷贝 1MB 并 fsync，放到后台并等首屏可交互后再做，
     * 不再拖慢 ANR 之后的那次冷启动。
     */
    fun capturePreviousAnrInBackground(context: Context) {
        val appContext = context.applicationContext
        previousAnrCapture.launch(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            shouldCapture = { shouldInspectPreviousAnr(appContext) },
            awaitStartup = { AppStartupWorkGate.awaitInteractiveContentOrTimeout() },
            capture = { capturePreviousAnrIfNeeded(appContext) }
        )
    }

    /** 读待处理报告前先等本次捕获结束，否则启动弹窗会漏掉刚写入的 ANR 报告 */
    suspend fun awaitPreviousAnrCapture() {
        previousAnrCapture.await(PREVIOUS_ANR_CAPTURE_WAIT_MS)
    }

    // 已有待处理报告时不必等启动门，安全模式页也就不会被这里拖住
    private fun shouldInspectPreviousAnr(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !CrashReportStore.hasPendingCrashReport(context)

    private fun capturePreviousAnrIfNeeded(context: Context) {
        if (!shouldInspectPreviousAnr(context)) {
            return
        }

        runCatching {
            capturePreviousAnrOnApi30(context)
        }.onFailure { error ->
            NPLogger.e(TAG, "Failed to inspect historical ANR exit info", error)
        }
    }

    fun triggerTestAnr(context: Context) {
        if (!BuildConfig.DEBUG) {
            ExceptionHandler.handleException(
                source = TAG,
                throwable = IllegalStateException(context.getString(AppR.string.debug_anr_test_unavailable))
            )
            return
        }

        // 只制造阻塞，不主动写安全模式标记，避免测试入口绕过系统 ANR 判定
        mainHandler.post {
            Thread.sleep(TEST_ANR_BLOCK_MS)
        }
    }

    @SuppressLint("NewApi")
    private fun capturePreviousAnrOnApi30(context: Context) {
        val activityManager = context.getSystemService(ActivityManager::class.java) ?: return
        val exitInfo = activityManager
            .getHistoricalProcessExitReasons(context.packageName, 0, 8)
            .firstOrNull { it.reason == ApplicationExitInfo.REASON_ANR }
            ?: return

        val captureKey = exitInfo.captureKey()
        val prefs = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(LAST_CAPTURED_EXIT_KEY, null) == captureKey) {
            return
        }

        val logFile = writeHistoricalExitReport(context, exitInfo)
        val marked = CrashReportStore.markPendingCrashIfAbsent(
            context = context,
            logFile = logFile,
            origin = CrashReportStore.CrashOrigin.Anr
        )
        if (!marked) {
            // 捕获期间本次启动已崩溃并留下报告，ANR 留到那份报告处理完后再记录
            logFile.delete()
            return
        }
        prefs.edit { putString(LAST_CAPTURED_EXIT_KEY, captureKey) }
    }

    @SuppressLint("NewApi")
    private fun writeHistoricalExitReport(
        context: Context,
        exitInfo: ApplicationExitInfo
    ): File {
        val logFile = CrashLogFiles.createCrashLogFile(context, prefix = "system_anr")
        FileOutputStream(logFile, false).use { output ->
            val header = buildString {
                appendLine("=== ANR Report ===")
                appendCommonHeader(
                    source = "Android ApplicationExitInfo",
                    type = "Historical Application Not Responding",
                    context = context
                )
                appendLine("Exit Timestamp: ${formatTimestamp(exitInfo.timestamp)}")
                appendLine("Exit Process: ${exitInfo.processName}")
                appendLine("Exit PID: ${exitInfo.pid}")
                appendLine("Exit Reason: ${exitInfo.reason}")
                appendLine("Exit Status: ${exitInfo.status}")
                appendLine("Exit Importance: ${exitInfo.importance}")
                appendLine("Exit PSS: ${exitInfo.pss} KB")
                appendLine("Exit RSS: ${exitInfo.rss} KB")
                appendLine("Exit Description: ${exitInfo.description.orEmpty()}")
                appendLine()
                appendLine("=== System ANR Trace ===")
            }
            output.write(header.toByteArray(Charsets.UTF_8))

            val traceCopied = exitInfo.traceInputStream?.use { traceInput ->
                copyLimited(traceInput, output, MAX_EXIT_TRACE_BYTES)
            }
            if (traceCopied == null) {
                output.write("No trace stream is available\n".toByteArray(Charsets.UTF_8))
            } else if (traceCopied) {
                output.write("\n\n[Trace truncated at $MAX_EXIT_TRACE_BYTES bytes]\n".toByteArray(Charsets.UTF_8))
            }
            output.fd.sync()
        }
        return logFile
    }

    private fun StringBuilder.appendCommonHeader(
        source: String,
        type: String,
        context: Context
    ) {
        appendLine("Time: ${formatTimestamp(System.currentTimeMillis())}")
        appendLine("Source: $source")
        appendLine("Type: $type")
        appendLine("Process: ${context.applicationInfo?.processName ?: "unknown"}")
        appendLine("Package: ${context.packageName}")
        appendLine("PID: ${Process.myPid()}")
        appendLine("Android Version: ${Build.VERSION.RELEASE}")
        appendLine("SDK Level: ${Build.VERSION.SDK_INT}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Brand: ${Build.BRAND}")
        appendLine("Device Code: ${Build.DEVICE}")
        appendLine("Product: ${Build.PRODUCT}")
        appendLine("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("App Version: ${BuildConfig.VERSION_NAME}")
        appendLine("Build Type: ${BuildConfig.BUILD_TYPE}")
        appendLine("Build UUID: ${BuildConfig.BUILD_UUID}")
    }

    private fun copyLimited(
        input: InputStream,
        output: FileOutputStream,
        byteLimit: Int
    ): Boolean {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var remaining = byteLimit
        while (remaining > 0) {
            val read = input.read(buffer, 0, min(buffer.size, remaining))
            if (read == -1) {
                return false
            }
            output.write(buffer, 0, read)
            remaining -= read
        }
        return input.read() != -1
    }

    private fun formatTimestamp(timestampMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date(timestampMs))
    }

    @SuppressLint("NewApi")
    private fun ApplicationExitInfo.captureKey(): String {
        return "$timestamp:$pid:$reason:$status"
    }
}

/** 启动期的一次性后台捕获：读取方等它结束，从未排过捕获时直接放行 */
internal class StartupCaptureGate {
    @Volatile
    private var pending: CompletableDeferred<Unit>? = null

    fun launch(
        scope: CoroutineScope,
        shouldCapture: () -> Boolean,
        awaitStartup: suspend () -> Unit,
        capture: () -> Unit
    ): Job {
        val done = CompletableDeferred<Unit>().also { pending = it }
        return scope.launch {
            try {
                if (shouldCapture()) {
                    awaitStartup()
                    capture()
                }
            } finally {
                done.complete(Unit)
            }
        }
    }

    /** @return 捕获已结束或从未排过；超时返回 false，调用方照常继续 */
    suspend fun await(timeoutMs: Long): Boolean {
        val done = pending ?: return true
        if (done.isCompleted) return true
        return withTimeoutOrNull(timeoutMs) { done.await() } != null
    }
}
