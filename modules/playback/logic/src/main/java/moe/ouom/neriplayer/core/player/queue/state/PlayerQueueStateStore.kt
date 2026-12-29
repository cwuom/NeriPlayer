package moe.ouom.neriplayer.core.player.queue.state
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.playingRow
import moe.ouom.neriplayer.data.model.SongItem

class PlayerQueueStateStore(private val identity: QueueSongIdentity) {
    private val lock = Any()
    @Volatile
    private var current = PlayerQueueSessionSnapshot()
    val playlistFlow: StateFlow<List<SongItem>>
        field = MutableStateFlow<List<SongItem>>(emptyList())
    val shuffleModeFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    fun snapshot(): PlayerQueueSnapshot = current.queue

    fun sessionSnapshot(): PlayerQueueSessionSnapshot = current

    fun select(index: Int) {
        synchronized(lock) {
            publishLocked(current.copy(queue = current.queue.selecting(index)))
        }
    }

    fun publish(playlist: List<SongItem>, currentIndex: Int): PlayerQueueSnapshot =
        synchronized(lock) {
            publishQueueLocked(PlayerQueueSnapshot.from(playlist, currentIndex))
        }

    fun update(
        transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?
    ): PlayerQueueSnapshot? = synchronized(lock) {
        // 变换只计算队列，播放器和磁盘操作留在锁外，避免阻塞其它队列写入
        val updated = transform(current.queue) ?: return@synchronized null
        publishQueueLocked(updated)
    }

    fun updatePlaylist(
        transform: (List<SongItem>) -> List<SongItem>?
    ): PlayerQueueSnapshot? = update { snapshot ->
        val updated = transform(snapshot.playlist) ?: return@update null
        PlayerQueueSnapshot.from(updated, snapshot.currentIndex)
    }

    /**
     * 改 [song] 的内容，返回改好的歌。队列里没有它，或者 [transform] 不想改时返回 null，队列不动
     *
     * 同一首歌排了几次时每一份都改，随机播放前的顺序里也改：只改一份的话，换到另一份又是旧的，
     * 几份内容不同还会让关闭随机播放时分不清哪一份原来在哪里。先问在播的那份，别的份只在它要改时才去找
     *
     * [transform] 要照着给它的那一份改，每次给出新的对象：几份成了同一个对象，就再也分不清哪一份在播
     */
    fun updateSongMatching(song: SongItem, transform: (SongItem) -> SongItem?): SongItem? = synchronized(lock) {
        val queue = current.queue
        val row = queue.playlist.playingRow(song, queue.currentIndex, identity::sameIdentity)
        val before = queue.playlist.getOrNull(row) ?: return@synchronized null
        val updated = transform(before) ?: return@synchronized null
        // 两边的顺序用的是同一批对象，改完也要是同一批，还原时才认得出每一份
        val edited = IdentityHashMap(mapOf(before to updated))
        projectSongs { songs ->
            songs.map { if (identity.sameIdentity(it, song)) edited.getOrPut(it) { transform(it) ?: it } else it }
        }
        updated
    }

    /**
     * 队列里的 [song]，没有时是 null。要按某一份的来源去改文件、存记录时用它
     *
     * 在线版和下载版都排着时先认和 [song] 同一份的，没有同一份才和 [updateSongMatching] 一样认在播的或者第一份
     */
    fun songMatching(song: SongItem): SongItem? = current.queue.let { queue ->
        val row = queue.playlist.playingRow(song, queue.currentIndex) { queued, wanted ->
            identity.sameIdentity(queued, wanted) && identity.samePlaybackSource(queued, wanted)
        }
        queue.playlist.getOrNull(if (row >= 0) row else queue.playlist.playingRow(song, queue.currentIndex, identity::sameIdentity))
    }

    fun projectSongs(transform: (List<SongItem>) -> List<SongItem>): Boolean = synchronized(lock) {
        val queue = projectSnapshot(current.queue, transform)
        val restore = current.shuffleRestore?.let { projectSnapshot(it, transform) }
        if (queue === current.queue && restore === current.shuffleRestore) return@synchronized false
        publishLocked(current.copy(queue = queue, shuffleRestore = restore))
        true
    }

    private fun projectSnapshot(
        snapshot: PlayerQueueSnapshot,
        transform: (List<SongItem>) -> List<SongItem>
    ): PlayerQueueSnapshot {
        val playlist = transform(snapshot.playlist)
        return if (playlist === snapshot.playlist) snapshot else PlayerQueueSnapshot.from(playlist, snapshot.currentIndex)
    }

    fun setLocalShuffle(
        enabled: Boolean,
        currentSong: SongItem?,
        shuffleRemaining: (MutableList<Int>) -> Unit = { it.shuffle() }
    ): PlayerQueueSnapshot? = synchronized(lock) {
        if (enabled == current.shuffleEnabled) return@synchronized null
        val restore = if (enabled) captureRestore(current.queue) else null
        val updated = if (enabled) {
            PlayerQueueNavigationOwner.sequentialShuffle(current.queue, shuffleRemaining)
        } else {
            PlayerQueueNavigationOwner.restoreShuffleOrder(
                current.queue, current.shuffleRestore?.playlist, currentSong,
                current.shuffleRestore?.currentIndex ?: -1, identity
            )
        }
        publishLocked(PlayerQueueSessionSnapshot(updated ?: current.queue, enabled, restore))
        updated
    }

    fun startPlayback(
        queue: PlayerQueueSnapshot,
        shuffleLocally: Boolean,
        shuffleRemaining: (MutableList<Int>) -> Unit = { it.shuffle() }
    ): PlayerQueueSnapshot = synchronized(lock) {
        val shouldShuffle = current.shuffleEnabled && shuffleLocally
        val restore = if (shouldShuffle) captureRestore(queue) else null
        val next = if (shouldShuffle) {
            PlayerQueueNavigationOwner.sequentialShuffle(queue, shuffleRemaining) ?: queue
        } else queue
        publishLocked(PlayerQueueSessionSnapshot(next, current.shuffleEnabled, restore))
        next
    }

    fun restoreSession(
        queue: PlayerQueueSnapshot,
        shuffleEnabled: Boolean,
        shuffleRestore: PlayerQueueSnapshot?
    ) = synchronized(lock) {
        val restore = shuffleRestore.takeIf { shuffleEnabled && queue.playlist.isNotEmpty() }
        publishLocked(PlayerQueueSessionSnapshot(queue, shuffleEnabled, restore))
    }

    fun setShuffleMode(enabled: Boolean, clearRestore: Boolean = false) = synchronized(lock) {
        publishLocked(current.copy(
            shuffleEnabled = enabled,
            shuffleRestore = if (clearRestore) null else current.shuffleRestore
        ))
    }

    fun clearShuffleRestore(): Boolean = synchronized(lock) {
        val hadRestore = current.shuffleRestore != null
        publishLocked(current.copy(shuffleRestore = null))
        hadRestore
    }

    private fun captureRestore(queue: PlayerQueueSnapshot): PlayerQueueSnapshot? =
        PlayerQueueNavigationOwner.captureShuffleRestore(queue)?.let {
            it.selecting(it.currentIndex.coerceAtLeast(0))
        }

    private fun publishQueueLocked(next: PlayerQueueSnapshot): PlayerQueueSnapshot {
        publishLocked(current.copy(
            queue = next,
            shuffleRestore = current.shuffleRestore.takeIf { next.playlist.isNotEmpty() }
        ))
        return next
    }

    private fun publishLocked(next: PlayerQueueSessionSnapshot) {
        current = next
        playlistFlow.value = next.queue.playlist
        shuffleModeFlow.value = next.shuffleEnabled
    }
}
