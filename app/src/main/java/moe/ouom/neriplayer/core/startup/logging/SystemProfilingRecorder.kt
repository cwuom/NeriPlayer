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
 * 请系统在卡死和内存不足时留下跟踪和内存快照。
 *
 * 进程这时多半已经没了，系统会等下次登记监听时再把结果交过来
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class SystemProfilingRecorder(private val app: Application) {
    private val onResult = Consumer<ProfilingResult>(::save)
    private var listening = false
    private var wanted = emptySet<Kind>()

    // 系统会记住上次进程的登记，所以刚启动时不知道登记了什么；被拒绝时也不算数，下次再试
    private var requested: Set<Kind>? = null

    /** 只留 [kinds] 里的记录，空的表示全部关掉；返回之后送到的其他记录都会删掉 */
    @Synchronized
    fun record(kinds: Set<Kind>) {
        wanted = kinds
        if (kinds == requested) return
        val manager = app.getSystemService(ProfilingManager::class.java) ?: return
        // 关掉后也一直听着：没有人听的话，系统已经写进应用目录的文件会一直留在那里
        if (!listening) listening = attempt { manager.registerForAllProfilingResults(Dispatchers.IO.asExecutor(), onResult) }
        val triggers = triggerTypes(kinds, Build.VERSION.SDK_INT).map { ProfilingTrigger.Builder(it).build() }
        val cleared = attempt { manager.clearProfilingTriggers() }
        val added = triggers.isEmpty() || listening && attempt { manager.addProfilingTriggers(triggers) }
        requested = kinds.takeIf { listening && cleared && added }
    }

    // 每一步各自容错，前一步失败时也要继续后面的
    private fun attempt(request: () -> Unit): Boolean =
        runCatching(request).logFailure(TAG) { "The system refused a profiling request" }.isSuccess

    private fun save(result: ProfilingResult) {
        val path = result.resultFilePath
        if (path == null) {
            NPLogger.w(TAG, "No record: trigger=${result.triggerType}, error=${result.errorCode}, message=${result.errorMessage}")
            return
        }
        recordKind(result.triggerType)?.let { keep(File(path), it) }
    }

    // 和 record 用同一把锁：关掉并清空之后，之前判断过的结果不会再写回来
    @Synchronized
    private fun keep(file: File, kind: Kind) {
        val stored = if (kind in wanted) SystemRecordFiles.store(SystemRecordFiles.directory(app), file, kind) else null
        if (stored == null) file.delete()
        NPLogger.i(TAG, "System record $kind: file=${stored?.name}, size=${stored?.length()}")
    }

    internal companion object {
        private const val TAG = "SystemRecord"

        /** 内存快照里可能有登录信息，只开「始终记录日志」的人不会想到有它，所以跟随调试模式 */
        fun wantedKinds(recordingLogs: Boolean, devMode: Boolean): Set<Kind> = when {
            !recordingLogs -> emptySet()
            devMode -> setOf(Kind.HangTrace, Kind.MemorySnapshot)
            else -> setOf(Kind.HangTrace)
        }

        fun triggerTypes(kinds: Set<Kind>, sdk: Int): List<Int> = buildList {
            if (Kind.HangTrace in kinds) add(ProfilingTrigger.TRIGGER_TYPE_ANR)
            // 内存快照要到 Android 17 才有
            if (Kind.MemorySnapshot in kinds && sdk >= Build.VERSION_CODES.CINNAMON_BUN) add(ProfilingTrigger.TRIGGER_TYPE_OOM)
        }

        fun recordKind(triggerType: Int): Kind? = when (triggerType) {
            ProfilingTrigger.TRIGGER_TYPE_ANR -> Kind.HangTrace
            ProfilingTrigger.TRIGGER_TYPE_OOM -> Kind.MemorySnapshot
            else -> null
        }
    }
}
