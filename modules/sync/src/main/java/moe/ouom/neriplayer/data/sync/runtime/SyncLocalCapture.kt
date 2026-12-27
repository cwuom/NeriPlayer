package moe.ouom.neriplayer.data.sync.runtime

import java.io.Closeable
import java.io.IOException
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset

/** 参与合并的本机快照，连同取它时的改动版本 */
internal class SyncLocalCapture private constructor(private val local: SyncLocalDataStore, first: Taken) : Closeable {
    private class Taken(val mutationVersion: Long, val dataset: SyncDataset)

    private var held: Taken? = first
    private val current: Taken get() = checkNotNull(held) { "Local sync snapshot is closed" }
    val mutationVersion: Long get() = current.mutationVersion
    val dataset: SyncDataset get() = current.dataset
    val isCurrent: Boolean get() = local.mutationVersion() == mutationVersion

    /** 只能在还没有合并结果引用旧快照时调用 */
    suspend fun refresh() {
        if (isCurrent && local.isPlaybackCurrent(dataset)) return
        close()
        held = take(local)
    }

    /** 之后只多了播放记录，歌单、收藏和删除记录都没动过；比较时本机又有变动就重新比，一直停不下来按动过处理 */
    suspend fun onlyPlaybackChanged(): Boolean {
        repeat(ATTEMPTS) {
            val latest = take(local)
            val same = latest.dataset.use { it.data.withoutPlayback() == dataset.data.withoutPlayback() }
            if (!same) return false
            if (local.mutationVersion() == latest.mutationVersion) return true
        }
        return false
    }

    override fun close() {
        val released = held
        held = null
        released?.dataset?.close()
    }

    companion object {
        private const val ATTEMPTS = 3

        suspend fun of(local: SyncLocalDataStore): SyncLocalCapture = SyncLocalCapture(local, take(local))

        // 切歌或保存播放位置时记录正在写盘，这时取快照会直接报错，等它写完再取
        private suspend fun take(local: SyncLocalDataStore): Taken {
            repeat(ATTEMPTS - 1) {
                try {
                    return read(local)
                } catch (busy: IOException) {
                    if (!local.awaitInitialized()) throw busy
                }
            }
            return read(local)
        }

        private suspend fun read(local: SyncLocalDataStore): Taken {
            val version = local.mutationVersion()
            return Taken(version, local.snapshot())
        }

        private fun SyncData.withoutPlayback(): SyncData = copy(
            lastModified = 0L, recentPlays = emptyList(), playbackStats = emptyList(), playbackStatBuckets = emptyList(),
            playlistUsageStats = emptyList(), localPlaylistPlaybackStats = emptyList(), localPlaylistPlaybackBuckets = emptyList()
        )
    }
}
