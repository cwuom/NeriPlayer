package moe.ouom.neriplayer.core.startup.logging

import android.app.Application
import android.os.Build
import android.os.ProfilingManager
import android.os.ProfilingResult
import android.os.ProfilingTrigger
import androidx.annotation.RequiresApi
import java.io.File
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.util.crash.SystemRecordFiles
import moe.ouom.neriplayer.util.crash.SystemRecordFiles.Kind

/**
 * 请系统在卡死和内存不足时留下跟踪和内存快照，只在记录日志时开启。
 *
 * 进程这时多半已经没了，系统会等下次登记监听时再把结果交过来
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class SystemProfilingRecorder(private val app: Application) {
    private val onResult = Consumer<ProfilingResult>(::save)

    // 系统会记住上次进程的登记，所以刚启动时还不知道是开是关，第一次设成关也要去撤掉
    @Volatile
    private var enabled: Boolean? = null

    fun setEnabled(value: Boolean) {
        if (value == enabled) return
        enabled = value
        val manager = app.getSystemService(ProfilingManager::class.java) ?: return
        if (value) start(manager) else stop(manager)
    }

    private fun start(manager: ProfilingManager) {
        attempt { manager.registerForAllProfilingResults(Dispatchers.IO.asExecutor(), onResult) }
        attempt { manager.addProfilingTriggers(triggerTypes(Build.VERSION.SDK_INT).map { ProfilingTrigger.Builder(it).build() }) }
    }

    private fun stop(manager: ProfilingManager) {
        attempt { manager.clearProfilingTriggers() }
        attempt { manager.unregisterForAllProfilingResults(onResult) }
    }

    // 每一步各自容错，清除触发条件失败时也要继续撤掉监听
    private fun attempt(request: () -> Unit) {
        runCatching(request).logFailure(TAG) { "The system refused a profiling request" }
    }

    private fun save(result: ProfilingResult) {
        val path = result.resultFilePath
        if (path == null) {
            NPLogger.w(TAG, "No record: trigger=${result.triggerType}, error=${result.errorCode}, message=${result.errorMessage}")
            return
        }
        recordKind(result.triggerType)?.let { keep(File(path), it) }
    }

    private fun keep(file: File, kind: Kind) {
        // 关掉日志之后才送到的不留
        val stored = if (enabled == true) SystemRecordFiles.store(SystemRecordFiles.directory(app), file, kind) else null
        if (stored == null) file.delete()
        NPLogger.i(TAG, "System record $kind: file=${stored?.name}, size=${stored?.length()}")
    }

    internal companion object {
        private const val TAG = "SystemRecord"

        fun triggerTypes(sdk: Int): List<Int> = buildList {
            add(ProfilingTrigger.TRIGGER_TYPE_ANR)
            // 内存快照要到 Android 17 才有
            if (sdk >= Build.VERSION_CODES.CINNAMON_BUN) add(ProfilingTrigger.TRIGGER_TYPE_OOM)
        }

        fun recordKind(triggerType: Int): Kind? = when (triggerType) {
            ProfilingTrigger.TRIGGER_TYPE_ANR -> Kind.HangTrace
            ProfilingTrigger.TRIGGER_TYPE_OOM -> Kind.MemorySnapshot
            else -> null
        }
    }
}
