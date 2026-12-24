package moe.ouom.neriplayer.data.sync.runtime.dataset

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.model.sync.forPublication
import java.io.Closeable

const val SYNC_PLAYBACK_PAGE_RECORDS = 256
internal const val SYNC_PLAYBACK_PAGE_BYTES = 1024 * 1024

enum class SyncPlaybackBucketOrder { DAY_IDENTITY, IDENTITY_DAY }

interface SyncPlaybackCursor<T> : Closeable {
    // 空页表示已经完整读取并校验文件尾部
    suspend fun nextPage(): List<T>
}

interface SyncPlaybackSource : Closeable {
    fun openTracks(): SyncPlaybackCursor<SyncTrackStat>
    fun openBuckets(order: SyncPlaybackBucketOrder = SyncPlaybackBucketOrder.DAY_IDENTITY): SyncPlaybackCursor<SyncPlaybackStatBucket>
}

interface SyncPlaybackSink : Closeable {
    suspend fun appendTracks(page: List<SyncTrackStat>)
    suspend fun appendBuckets(page: List<SyncPlaybackStatBucket>)
    suspend fun seal(): SyncPlaybackSource
}

class SyncDataset(
    val data: SyncData,
    val playback: SyncPlaybackSource,
    val capturedPlaybackRevision: Long? = null,
    /** 收听统计和截取时一样，不必再写回本地 */
    val playbackMatchesCaptured: Boolean = false,
    /** 里面有这台设备还没有的情绪。统计没变时也可能有 */
    val playbackOffersMoods: Boolean = !playbackMatchesCaptured
) : Closeable {
    init {
        require(data.playbackStats.isEmpty()) { "Playback tracks must use the disk dataset" }
        require(data.playbackStatBuckets.isEmpty()) { "Playback buckets must use the disk dataset" }
    }

    override fun close() = playback.close()
}

data class SyncDatasetRemoteSnapshot<TVersion>(
    val dataset: SyncDataset?,
    val version: TVersion,
    val requiresMigrationUpload: Boolean = false
)

data class SyncDatasetMergeResult(val dataset: SyncDataset, val syncResult: SyncResult) {
    // 上传和变更检测共用同一视图，播放数据仍由本地应用使用的 dataset 负责释放
    internal val publication: SyncDataset = publicationView()

    private fun publicationView(): SyncDataset {
        val data = syncResult.forPublication(dataset.data)
        if (data === dataset.data) return dataset
        return SyncDataset(data, dataset.playback,
            dataset.capturedPlaybackRevision, dataset.playbackMatchesCaptured, dataset.playbackOffersMoods)
    }
}

interface SyncPlaybackDatasetStore {
    fun newSink(): SyncPlaybackSink

    // 已知严格有序的数据可避免再次外排，通用实现保留原有写入方式
    fun newOrderedSink(): SyncPlaybackSink = newSink()

    suspend fun fromLegacy(data: SyncData): SyncDataset = newSink().use { sink ->
        for (page in data.playbackStats.asSequence().chunked(SYNC_PLAYBACK_PAGE_RECORDS)) sink.appendTracks(page)
        for (page in data.playbackStatBuckets.asSequence().chunked(SYNC_PLAYBACK_PAGE_RECORDS)) sink.appendBuckets(page)
        SyncDataset(data.copy(playbackStats = emptyList(), playbackStatBuckets = emptyList()), sink.seal())
    }
}
