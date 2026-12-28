package moe.ouom.neriplayer.core.download

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout

/**
 * 记下用例开始时已有的后台协程，结束时取消用例自己启动的
 *
 * 下载管理器和存储快照是进程级单例。被取消的协程可能刚启动了下一个，只取消一遍会漏掉它，
 * 它随后在别的用例里找不到宿主或数据库而崩溃，所以要取消到一个都不剩
 */
internal class TestBackgroundWork {
    private val before = running().toSet()

    suspend fun cancelNew() = withTimeout(10_000L) {
        while (true) {
            val left = running() - before
            if (left.isEmpty()) break
            left.forEach { it.cancelAndJoin() }
        }
    }

    private fun running(): List<Job> =
        checkNotNull(GlobalDownloadManager.scope.coroutineContext[Job]).children.toList() +
            ManagedDownloadStorage.snapshotJobsForTest()
}
