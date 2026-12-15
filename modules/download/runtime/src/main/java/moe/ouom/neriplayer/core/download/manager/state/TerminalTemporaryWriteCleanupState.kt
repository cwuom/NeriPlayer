package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.policy.TerminalTemporaryWriteCleanupBatch

/**
 * 最终发布后的临时写入清理：待清理目标、唤醒标记与后台清理任务
 * 三者只在 [mutex] 内读写；[mutex] 公开是为了让测试在测量窗口内暂停清理
 */
internal class TerminalTemporaryWriteCleanupState {
    val mutex = Mutex()
    private val batch = TerminalTemporaryWriteCleanupBatch()
    private var wakeRequested = false
    private var job: Job? = null

    /** 无锁读取，仅供观察；判断是否需要新任务一律在锁内完成 */
    val currentJob: Job?
        get() = job

    /**
     * 登记目标并请求唤醒；已有活跃清理任务时由它接手，否则在锁内调用 [launchCleanup]
     * 新任务首次取批次也要拿锁，因此不会早于这里的登记
     */
    suspend fun enqueue(targetNames: Collection<String>, launchCleanup: () -> Job) {
        mutex.withLock {
            batch.addAll(targetNames)
            wakeRequested = true
            if (job?.isActive == true) {
                return@withLock
            }
            job = launchCleanup()
        }
    }

    /** 取走当前批次并消费唤醒标记，返回 (目标, 是否请求过清理) */
    suspend fun takePending(): Pair<List<String>, Boolean> = mutex.withLock {
        val targets = batch.takeAll()
        val requested = wakeRequested
        wakeRequested = false
        targets to requested
    }

    /** 没有新目标也没有新唤醒时注销任务并返回 false，否则返回 true 让任务继续 */
    suspend fun retireIfIdle(): Boolean = mutex.withLock {
        if (batch.isEmpty() && !wakeRequested) {
            job = null
            false
        } else {
            true
        }
    }
}
