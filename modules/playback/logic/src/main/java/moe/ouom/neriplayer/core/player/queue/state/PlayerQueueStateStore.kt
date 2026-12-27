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
            val queue = current.queue.selecting(index)
            val restore = if (queue.currentIndex == current.queue.currentIndex) current.shuffleRestore else restoreFor(queue)
            publishLocked(current.copy(queue = queue, shuffleRestore = restore))
        }
    }

    /** 换到同一首歌的另一份之后，开始随机时记下的位置就不可信了，退回按歌查找 */
    private fun restoreFor(queue: PlayerQueueSnapshot): PlayerQueueSnapshot? {
        val restore = current.shuffleRestore ?: return null
        val song = queue.playlist.getOrNull(queue.currentIndex) ?: return restore
        val recorded = restore.playlist.getOrNull(restore.currentIndex) ?: return restore
        if (!identity.sameIdentity(recorded, song)) return restore
        return restore.selecting(restore.playlist.indexOfFirst { identity.sameIdentity(it, song) })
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

    fun updateQueuedDurationIfUnknown(song: SongItem, durationMs: Long): Boolean = synchronized(lock) {
        val queue = current.queue
        val selected = queue.playlist.getOrNull(queue.currentIndex)
        if (selected != null && identity.sameIdentity(selected, song)) {
            if (selected.durationMs > 0L) return@synchronized false
            // 同一首歌排了几次时，补的是正在播的这一份
            val playlist = queue.playlist.toMutableList().also { it[queue.currentIndex] = selected.copy(durationMs = durationMs) }
            updatePlaylist { playlist }
            return@synchronized true
        }
        // 迟到的回调更新第一个匹配项
        updateSongMatching(song) { queued ->
            if (queued.durationMs <= 0L) queued.copy(durationMs = durationMs) else null
        } != null
    }

    fun updateSongMatching(
        song: SongItem,
        transform: (SongItem) -> SongItem?
    ): SongItem? {
        var updatedSong: SongItem? = null
        updatePlaylist { playlist ->
            val index = playlist.indexOfFirst { identity.sameIdentity(it, song) }
            if (index < 0) return@updatePlaylist null
            val updated = transform(playlist[index]) ?: return@updatePlaylist null
            updatedSong = updated
            playlist.toMutableList().also { it[index] = updated }
        }
        return updatedSong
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
