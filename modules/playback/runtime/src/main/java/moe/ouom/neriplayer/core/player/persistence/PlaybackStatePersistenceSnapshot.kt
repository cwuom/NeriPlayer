package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.data.identity.sameIdentityAs

import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.core.player.persistence.toPersistedSongItem
import moe.ouom.neriplayer.core.player.persistence.withPlaybackState
import moe.ouom.neriplayer.core.player.queue.policy.positionBeforeShuffle
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels

internal enum class PlaybackStateWrite {
    NONE,
    CLEAR,
    REPLACE_QUEUE,
    UPDATE_PLAYBACK
}

internal class PlaybackStatePersistenceSnapshot private constructor(
    val queue: PlayerQueueSnapshot,
    val playback: PersistedPlaybackState,
    private val restoreFallback: Int,
    private val restorePlaylist: List<SongItem>?
) {
    // 外部列表可能继续被编辑，只有队列快照已经持有独立副本
    constructor(
        queue: PlayerQueueSnapshot,
        playback: PersistedPlaybackState,
        shuffleRestorePlaylist: List<SongItem>?,
        shuffleRestoreIndex: Int
    ) : this(
        queue, playback, shuffleRestoreIndex,
        if (playback.shuffleEnabled == true) shuffleRestorePlaylist?.toList() else null
    )

    constructor(
        session: PlayerQueueSessionSnapshot,
        playback: PersistedPlaybackState,
        keepShuffleMode: Boolean
    ) : this(
        session.queue,
        playback.copy(shuffleEnabled = keepShuffleMode && session.shuffleEnabled),
        session.shuffleRestore?.currentIndex ?: -1,
        if (keepShuffleMode && session.shuffleEnabled) session.shuffleRestore?.playlist else null
    )

    // 在整个队列里找当前歌曲，留给 IO 线程写盘时再算，采集现场的主线程不等它
    val shuffleRestoreIndex: Int? by lazy { resolveRestoreIndex(restoreFallback) }

    init {
        require(playback.index == queue.currentIndex)
        require(playback.positionMs >= 0L)
    }

    fun writeAfter(previous: PlaybackStatePersistenceSnapshot?): PlaybackStateWrite {
        if (queue.playlist.isEmpty()) return emptyQueueWrite(previous)
        if (requiresQueueReplacement(previous)) return PlaybackStateWrite.REPLACE_QUEUE
        // 随机播放时每次切歌都会改变恢复位置，它和进度一样只占一行，不必重写整个队列
        return if (playback != previous?.playback || restoreIndexChanged(previous)) {
            PlaybackStateWrite.UPDATE_PLAYBACK
        } else {
            PlaybackStateWrite.NONE
        }
    }

    private fun restoreIndexChanged(previous: PlaybackStatePersistenceSnapshot): Boolean =
        !sameRestoreSelection(previous) && shuffleRestoreIndex != previous.shuffleRestoreIndex

    fun sameRestoreSelection(previous: PlaybackStatePersistenceSnapshot): Boolean =
        queue.playlist === previous.queue.playlist && queue.currentIndex == previous.queue.currentIndex &&
            restorePlaylist === previous.restorePlaylist && restoreFallback == previous.restoreFallback &&
            playback.shuffleEnabled == previous.playback.shuffleEnabled

    private fun resolveRestoreIndex(fallback: Int): Int? {
        if (playback.shuffleEnabled != true) return null
        return currentSongRestoreIndex() ?: fallback.takeIf { it >= 0 }
    }

    private fun currentSongRestoreIndex(): Int? {
        val currentSong = queue.playlist.getOrNull(queue.currentIndex)
        return restorePlaylist?.let { queue.positionBeforeShuffle(it, restoreFallback, currentSong, AppQueueSongIdentity) }
    }

    private fun emptyQueueWrite(previous: PlaybackStatePersistenceSnapshot?): PlaybackStateWrite =
        if (previous?.queue?.playlist?.isEmpty() == true && playback == previous.playback) {
            PlaybackStateWrite.NONE
        } else {
            PlaybackStateWrite.CLEAR
        }

    private fun requiresQueueReplacement(previous: PlaybackStatePersistenceSnapshot?): Boolean =
        previous == null || queue.playlist !== previous.queue.playlist ||
            (restorePlaylist !== previous.restorePlaylist && restorePlaylist != previous.restorePlaylist)

    fun toPersistedState(): PersistedState {
        val currentSong = queue.playlist.getOrNull(queue.currentIndex)
        return PersistedState(
            playlist = queue.playlist.mapIndexed { index, song ->
                // 仅保存当前歌曲的内嵌歌词，避免反复序列化整队长文本
                SongLabels.original(song).toPersistedSongItem(includeLyrics = index == queue.currentIndex)
            },
            index = queue.currentIndex,
            shuffleRestorePlaylist = restorePlaylist?.map { song ->
                SongLabels.original(song).toPersistedSongItem(includeLyrics = currentSong?.sameIdentityAs(song) == true)
            },
            shuffleRestoreIndex = shuffleRestoreIndex
        ).withPlaybackState(playback)
    }
}
