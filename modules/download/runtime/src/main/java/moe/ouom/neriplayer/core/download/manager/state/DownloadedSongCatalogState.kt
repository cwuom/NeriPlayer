package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.data.model.download.DownloadedSong

/**
 * 内存中的已下载歌曲 catalog：可见列表、查找索引、所属存储 root 与两条修订号
 *
 * 跨字段发布由调用方持有 [mutationLock] 完成，这里的写方法不自行加锁，
 * 以免把调用方原有的一个临界区拆成多段
 */
internal class DownloadedSongCatalogState {
    val mutationLock = Any()
    val metadataSyncMutex = Mutex()

    private val songsState = MutableStateFlow<List<DownloadedSong>>(emptyList())
    val songs: StateFlow<List<DownloadedSong>> = songsState.asStateFlow()

    private val legacyPreviewClipsState = MutableStateFlow<Map<String, Long>>(emptyMap())
    val legacyPreviewClips: StateFlow<Map<String, Long>> = legacyPreviewClipsState.asStateFlow()

    private val presenceVersionState = MutableStateFlow(0)
    val presenceVersion: StateFlow<Int> = presenceVersionState.asStateFlow()

    @Volatile
    var index = DownloadedSongCatalogIndex.EMPTY
        private set

    private val readyState = MutableStateFlow(false)
    val readiness: StateFlow<Boolean> = readyState.asStateFlow()
    val ready: Boolean get() = readyState.value

    // 区分"切换目录后扫描到的真空"与"同目录 SAF 瞬时空列举"：只有 root 相同时才启用可疑空保护
    @Volatile
    var rootKey: String? = null
        private set

    private val persistenceRevisionCounter = AtomicLong(0L)
    private val metadataRevisionCounter = AtomicLong(0L)

    fun publishSongs(songs: List<DownloadedSong>) {
        songsState.value = songs
    }

    fun updateLegacyPreviewClips(clips: Map<String, Long>) {
        legacyPreviewClipsState.value = clips
    }

    fun bumpPresenceVersion() {
        presenceVersionState.value += 1
    }

    fun updateIndex(index: DownloadedSongCatalogIndex) {
        this.index = index
    }

    fun markReady() {
        readyState.value = true
    }

    fun updateRootKey(rootKey: String?) {
        this.rootKey = rootKey
    }

    fun persistenceRevision(): Long = persistenceRevisionCounter.get()

    fun advancePersistenceRevision(): Long = persistenceRevisionCounter.incrementAndGet()

    fun metadataRevision(): Long = metadataRevisionCounter.get()

    fun advanceMetadataRevision(): Long = metadataRevisionCounter.incrementAndGet()

    @VisibleForTesting
    fun captureIndexStateForTest(): () -> Unit {
        val previousIndex = index
        val previousReady = ready
        val previousRootKey = rootKey
        return {
            index = previousIndex
            readyState.value = previousReady
            rootKey = previousRootKey
        }
    }

    @VisibleForTesting
    fun restoreCountersForTest(
        persistenceRevision: Long,
        metadataRevision: Long,
        presenceVersion: Int
    ) {
        persistenceRevisionCounter.set(persistenceRevision)
        metadataRevisionCounter.set(metadataRevision)
        presenceVersionState.value = presenceVersion
    }
}
