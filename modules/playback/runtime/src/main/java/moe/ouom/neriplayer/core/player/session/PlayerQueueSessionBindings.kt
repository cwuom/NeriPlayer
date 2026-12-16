package moe.ouom.neriplayer.core.player.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStateSnapshot
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.SongItem

internal class PlayerQueueSessionBindings(private val store: PlayerQueueStateStore) {
    private val _playlistStarts = MutableStateFlow(0L)

    /**
     * 每次队列里的歌曲对象被调用方传入的平台数据换掉时加一：用一张歌单开始新队列（重播同一张也算），
     * 或点播、插入一首队列里已有的歌。队列内的重排和歌曲更新不算
     */
    val playlistStarts: StateFlow<Long> = _playlistStarts.asStateFlow()

    /**
     * 调用方传入的歌放进了队列。existingIndex >= 0 表示它换掉了队列里同一首歌的旧对象：
     * 身份集合没变，但投影到旧对象上的歌词覆盖没了
     */
    fun noteSongPlacedInQueue(existingIndex: Int) {
        if (existingIndex >= 0) _playlistStarts.update { it + 1 }
    }

    fun prepareForNewEngine() {
        // 新 Media3 引擎默认关闭随机模式，持久化模式随后由恢复流程应用
        store.setShuffleMode(false, clearRestore = true)
    }

    fun startPlaylist(
        songs: List<SongItem>,
        startIndex: Int,
        commandSource: PlaybackCommandSource,
        shuffleRemaining: (MutableList<Int>) -> Unit = { it.shuffle() }
    ): PlayerQueueSnapshot? {
        val requested = PlayerQueueSnapshot.from(songs, startIndex.coerceIn(songs.indices))
        val started = store.startPlayback(
            requested, commandSource != PlaybackCommandSource.REMOTE_SYNC, shuffleRemaining
        )
        // 队列发布之后才通知，观察方读到的一定是新队列
        _playlistStarts.update { it + 1 }
        return started.takeUnless { it === requested }
    }

    fun restore(snapshot: RestoredPlayerStateSnapshot): Boolean {
        if (snapshot.playlist.isEmpty()) {
            store.publish(emptyList(), -1)
            return false
        }
        store.restoreSession(
            PlayerQueueSnapshot.from(snapshot.playlist, snapshot.currentIndex),
            snapshot.shuffleEnabled,
            snapshot.shuffleRestorePlaylist?.let {
                PlayerQueueSnapshot.from(it, snapshot.shuffleRestoreIndex)
            }
        )
        return true
    }
}
