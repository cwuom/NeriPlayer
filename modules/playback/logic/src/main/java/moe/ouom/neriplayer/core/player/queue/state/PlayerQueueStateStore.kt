package moe.ouom.neriplayer.core.player.queue.state
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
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

    /** 队列里的 [song]。同一首歌排了几次时和 [updateSongMatching] 认的是同一份 */
    fun songMatching(song: SongItem): SongItem? = current.queue.let { it.playlist.getOrNull(it.indexMatching(song)) }

    /** [songMatching] 排在第几，队列里没有时是 -1 */
    fun indexMatching(song: SongItem): Int = current.queue.indexMatching(song)

    /** 修改 [song] 时正在播的 [playing] 要不要跟着变。队列里另有要改的那一份时，在播的这一份保持原样 */
    fun editReaches(playing: SongItem?, song: SongItem): Boolean {
        if (playing == null || !identity.sameIdentity(playing, song)) return false
        return identity.samePlaybackSource(playing, song) || songMatching(song)?.let { identity.samePlaybackSource(it, song) } != true
    }

    /** 修改队列里的 [song]，其它几份不动。认哪一份见 [indexMatching] */
    fun updateSongMatching(
        song: SongItem,
        transform: (SongItem) -> SongItem?
    ): SongItem? {
        var updatedSong: SongItem? = null
        update { queue ->
            val index = queue.indexMatching(song)
            val updated = queue.playlist.getOrNull(index)?.let(transform) ?: return@update null
            updatedSong = updated
            PlayerQueueSnapshot.from(queue.playlist.toMutableList().also { it[index] = updated }, queue.currentIndex)
        }
        return updatedSong
    }

    /**
     * 同一首歌排了几次时，先认和 [song] 同一份的，在线版和下载版不能混；还分不出来就认正在播的，都没有在播才认第一个
     *
     * 队列里没有时返回 -1
     */
    private fun PlayerQueueSnapshot.indexMatching(song: SongItem): Int {
        val playing = playlist.getOrNull(currentIndex)?.takeIf { identity.sameIdentity(it, song) }
        if (playing != null && identity.samePlaybackSource(playing, song)) return currentIndex
        var first = -1
        playlist.forEachIndexed { index, queued ->
            if (!identity.sameIdentity(queued, song)) return@forEachIndexed
            if (identity.samePlaybackSource(queued, song)) return index
            if (first < 0) first = index
        }
        return if (playing != null) currentIndex else first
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
