package moe.ouom.neriplayer.core.download.execution.clear

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage

private val RUNNING_COMMIT_WAIT_LIMIT = 30.seconds

/**
 * 不搬文件，直接换到另一个下载目录
 *
 * 残留下载的收尾按当前目录记录文件，中途换掉会把旧目录的文件记到新目录名下，所以先等它们结束。
 * 等不到就什么都不改并返回 false
 */
suspend fun switchDownloadDirectory(
    uri: String?,
    label: String?,
    waitLimit: Duration = RUNNING_COMMIT_WAIT_LIMIT
): Boolean {
    // 刚拿到闸门就超时的话返回值会丢，记在外面才能保证归还
    var closedFence: AutoCloseable? = null
    try {
        withTimeoutOrNull(waitLimit) { closedFence = ManagedDownloadDirectoryMutationFence.closeAndDrain() }
        if (closedFence == null) {
            NPLogger.w("DownloadDirectory", "旧目录的收尾迟迟没有结束，这次不换目录: waited=$waitLimit")
            return false
        }
        ManagedDownloadStorage.updateConfiguredTreeUri(uri)
        ManagedDownloadStorage.updateCustomDirectoryLabel(label)
        return true
    } finally {
        closedFence?.close()
    }
}
