package moe.ouom.neriplayer.core.download.manager.state

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.cleanup.DownloadedSongDeleteVisibility
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress

/**
 * 已下载歌曲删除的进程内状态：删除互斥、按歌曲计数的删除屏障、列表可见性与对外进度
 */
internal class DownloadedSongDeleteState {
    val mutex = Mutex()
    val visibility = DownloadedSongDeleteVisibility()

    // 同一首歌可能被多轮删除重叠持有，计数归零才放行下载
    private val deletionCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val deleteIdGenerator = AtomicLong(0L)

    private val progressState = MutableStateFlow<DownloadedSongDeleteProgress?>(null)
    val progress: StateFlow<DownloadedSongDeleteProgress?> = progressState.asStateFlow()

    private val failureDismissedState = MutableStateFlow(false)
    val failureDismissed: StateFlow<Boolean> = failureDismissedState.asStateFlow()

    fun beginDeletion(songKey: String) {
        deletionCounts.compute(songKey) { _, current ->
            (current ?: AtomicInteger()).apply { incrementAndGet() }
        }
    }

    fun endDeletion(songKey: String) {
        deletionCounts.computeIfPresent(songKey) { _, count ->
            count.takeIf { it.decrementAndGet() > 0 }
        }
    }

    fun isDeleting(songKey: String): Boolean = deletionCounts.containsKey(songKey)

    fun hasDeletions(): Boolean = deletionCounts.isNotEmpty()

    fun nextDeleteId(): Long = deleteIdGenerator.incrementAndGet()

    fun publishProgress(progress: DownloadedSongDeleteProgress?) {
        progressState.value = progress
    }

    fun updateProgress(
        transform: (DownloadedSongDeleteProgress?) -> DownloadedSongDeleteProgress?
    ) {
        progressState.update(transform)
    }

    fun updateFailureDismissed(dismissed: Boolean) {
        failureDismissedState.value = dismissed
    }
}
