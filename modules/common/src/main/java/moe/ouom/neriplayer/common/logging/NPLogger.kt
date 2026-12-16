package moe.ouom.neriplayer.common.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.common.BuildConfig
import moe.ouom.neriplayer.common.io.clearAllFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by

 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.util/NPLogger
 * Created: 2025/8/11
 */

object NPLogger {
    private const val MAX_LOG_FILES = 40
    private const val MAX_LOG_BYTES = 64L * 1024 * 1024
    private const val FLUSH_TIMEOUT_MS = 1_000L
    private const val CLEARED_AT_FILE = "diagnostic_log_cleared_at"

    private var appTag: String = BuildConfig.TAG
    @Volatile
    var isFileLoggingEnabled = false
        private set
    private var initialized = false
    @Volatile
    private var fileHeader: () -> String = { "" }

    private val logScope = CoroutineScope(Dispatchers.IO)

    private val recentLogs = RecentLogBuffer(capacity = 300)

    // 开关在启动后才读得到，读到之前先排队，冷启动最早的日志才不会丢
    private val appSink = LogFileSink(logScope, capacity = 4_096, history = recentLogs, onNewFile = ::pruneOldFiles)

    // logcat 自带环形缓冲，晚半秒落盘也能补回，攒批写减少磁盘唤醒
    private val systemSink = LogFileSink(logScope, capacity = 8_192, batchDelayMs = 500L, onNewFile = ::pruneOldFiles)
    private val systemCapture = SystemLogCapture(onLine = { line -> systemSink.offer { line + "\n" } })

    /**
     * Initializes the logger. Prefer calling once early (e.g., Application.onCreate).
     * Safe to call repeatedly; it is idempotent except when toggling file logging.
     *
     * @param context The application context, used for resolving log directory paths.
     * @param defaultTag Optional global log TAG; defaults to BuildConfig.TAG.
     * @param enableFileLogging Whether to enable file logging at init time (can be changed later).
     */
    fun init(context: Context, defaultTag: String? = null, enableFileLogging: Boolean = false) {
        defaultTag?.let { this.appTag = it }
        setFileLoggingEnabled(context, enableFileLogging)
        if (!initialized) {
            initialized = true
            i("Logger initialized (fileLogging=$isFileLoggingEnabled)")
        }
    }

    /** Text written at the top of every log file, so a single exported file explains its environment. */
    fun setFileHeader(provider: () -> String) {
        fileHeader = provider
    }

    private fun openLogFile(context: Context, sink: LogFileSink, prefix: String): Boolean {
        try {
            val logDir = resolveLogDirectory(context)
            if (!logDir.exists() && !logDir.mkdirs()) {
                Log.e(appTag, "Failed to create log directory")
                return false
            }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
            sink.open(logDir, "${prefix}_$timestamp") { fileHeader() }
            Log.i(appTag, "File logging enabled. Logs will be saved to: ${sink.activeFile?.absolutePath}")
            return true
        } catch (t: Throwable) {
            Log.e(appTag, "Failed to setup log file", t)
            return false
        }
    }

    /**
     * Dynamically toggles file logging. Creates a new log file when enabling.
     */
    @Synchronized
    fun setFileLoggingEnabled(context: Context, enabled: Boolean) {
        if (enabled && isFileLoggingEnabled && appSink.activeFile != null) return
        isFileLoggingEnabled = enabled && openLogFile(context, appSink, "log")
        if (!isFileLoggingEnabled) appSink.close()
    }

    /**
     * Records everything this app's processes print to logcat next to the app log: framework,
     * codec, native and third-party library messages that never go through [NPLogger].
     */
    @Synchronized
    fun setSystemLogCaptureEnabled(context: Context, enabled: Boolean) {
        if (enabled == systemCapture.isRunning) return
        if (enabled && openLogFile(context, systemSink, "logcat")) {
            systemCapture.ignoreBefore = readClearedAt(context)
            systemCapture.start()
        } else {
            systemCapture.stop()
            systemSink.close()
        }
        i("System log capture ${if (systemCapture.isRunning) "started" else "stopped"}")
    }

    /** Writes queued entries before the process dies, waiting at most [FLUSH_TIMEOUT_MS]. */
    fun flush() = flushWithin(FLUSH_TIMEOUT_MS, listOf(appSink, systemSink))

    /** The most recent entries, kept in memory even while file logging is off. */
    fun recentLogs(): String = recentLogs.render()

    private fun pruneOldFiles() {
        val active = listOfNotNull(appSink.activeFile, systemSink.activeFile)
        val directory = active.firstOrNull()?.parentFile ?: return
        pruneLogFiles(directory, active.toSet(), LogFileSink.DEFAULT_MAX_FILE_BYTES, MAX_LOG_FILES, MAX_LOG_BYTES)
    }

    /** Also forgets queued, remembered and not yet captured entries, so cleared logs cannot come back. */
    fun clearLogFiles(context: Context): Boolean {
        val directory = resolveLogDirectory(context)
        markCleared(context)
        val truncated = appSink.truncate() and systemSink.truncate()
        if (!directory.exists()) return truncated

        val active = setOfNotNull(appSink.activeFile, systemSink.activeFile)
        val cleared = clearAllFiles(directory.listFiles().orEmpty().filterNot(active::contains)) { entry ->
            runCatching { entry.deleteRecursively() }.getOrDefault(false)
        }
        if (!directory.exists()) {
            directory.mkdirs()
        }
        return cleared && truncated
    }

    // 关闭再开启或重启进程后仍要生效，所以落到文件
    private fun markCleared(context: Context) {
        val clearedAt = formatDiagnosticTime(System.currentTimeMillis())
        systemCapture.ignoreBefore = clearedAt
        runCatching { File(context.filesDir, CLEARED_AT_FILE).writeText(clearedAt) }
            .onFailure { Log.w(appTag, "Failed to remember when logs were cleared", it) }
    }

    private fun readClearedAt(context: Context): String? = runCatching {
        File(context.filesDir, CLEARED_AT_FILE).takeIf(File::exists)?.readText()
    }.getOrNull()

    private fun log(level: Int, tag: String?, message: Any?, tr: Throwable? = null) =
        log(level, tag, message, tr, debugBuild = BuildConfig.DEBUG)

    internal fun log(level: Int, tag: String?, message: Any?, tr: Throwable?, debugBuild: Boolean) {
        // Release 构建中不输出 DEBUG/VERBOSE 级别日志到 logcat，防止敏感信息泄露
        val visibleInLogcat = debugBuild || level > Log.DEBUG
        if (level == Log.VERBOSE && !visibleInLogcat) return
        val finalTag = qualifiedTag(tag)
        val finalMessage = formatMessage(message)
        if (visibleInLogcat) writeToLogcat(level, finalTag, finalMessage, tr)
        if (level == Log.VERBOSE) return
        appSink.offer(LogEntry.now(level, finalTag, finalMessage, tr))
    }

    private fun qualifiedTag(tag: String?): String = if (tag != null && tag != appTag) "$appTag: $tag" else appTag

    private fun writeToLogcat(level: Int, tag: String, message: String, tr: Throwable?) {
        when (level) {
            Log.DEBUG -> Log.d(tag, message, tr)
            Log.INFO -> Log.i(tag, message, tr)
            Log.WARN -> Log.w(tag, message, tr)
            Log.ERROR -> Log.e(tag, message, tr)
            Log.VERBOSE -> Log.v(tag, message, tr)
        }
    }

    /**
     * Formats messages of various types into a readable string.
     */
    private fun formatMessage(message: Any?): String {
        return when (message) {
            null -> "null"
            is String -> message
            is JSONObject -> message.toString(4)
            is JSONArray -> message.toString(4)
            is Collection<*> -> message.joinToString(prefix = "[", postfix = "]")
            is Array<*> -> message.joinToString(prefix = "[", postfix = "]")
            else -> message.toString()
        }
    }

    fun d(tag: String, message: Any?, tr: Throwable? = null) = log(Log.DEBUG, tag, message, tr)
    fun d(message: Any?, tr: Throwable? = null) = log(Log.DEBUG, null, message, tr)

    fun i(tag: String, message: Any?, tr: Throwable? = null) = log(Log.INFO, tag, message, tr)
    fun i(message: Any?, tr: Throwable? = null) = log(Log.INFO, null, message, tr)

    fun w(tag: String, message: Any?, tr: Throwable? = null) = log(Log.WARN, tag, message, tr)
    fun w(message: Any?, tr: Throwable? = null) = log(Log.WARN, null, message, tr)

    fun e(tag: String, message: Any?, tr: Throwable? = null) = log(Log.ERROR, tag, message, tr)
    fun e(message: Any?, tr: Throwable? = null) = log(Log.ERROR, null, message, tr)

    /** 有后备路径的失败，只留一行原因链，不附整段堆栈 */
    fun fallback(tag: String, message: String, error: Throwable) = d(tag, "$message: ${error.describeCauseChain()}")

    fun v(tag: String, message: Any?, tr: Throwable? = null) = log(Log.VERBOSE, tag, message, tr)
    fun v(message: Any?, tr: Throwable? = null) = log(Log.VERBOSE, null, message, tr)

    /**
     * Returns the directory where log files are stored.
     * @param context The application context.
     * @return The log directory File object, or null if not available.
     */
    fun getLogDirectory(context: Context): File? {
        if (!isFileLoggingEnabled) return null

        val directory = resolveLogDirectory(context)

        if (!directory.exists()) {
            directory.mkdirs()
        }

        return directory
    }

    private fun resolveLogDirectory(context: Context): File {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(baseDir, "logs")
    }
}
