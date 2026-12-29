package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.data.identity.sameIdentityAs

import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedSongItem
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.core.player.persistence.toPersistedSongItem
import moe.ouom.neriplayer.core.player.persistence.withPlaybackState
import moe.ouom.neriplayer.core.player.queue.policy.positionBeforeShuffle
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

    private val currentSong: SongItem? get() = queue.playlist.getOrNull(queue.currentIndex)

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

    private fun currentSongRestoreIndex(): Int? =
        restorePlaylist?.let { queue.positionBeforeShuffle(it, restoreFallback, currentSong, SongItem::sameIdentityAs) }

    private fun emptyQueueWrite(previous: PlaybackStatePersistenceSnapshot?): PlaybackStateWrite =
        if (previous?.queue?.playlist?.isEmpty() == true && playback == previous.playback) {
            PlaybackStateWrite.NONE
        } else {
            PlaybackStateWrite.CLEAR
        }

    private fun requiresQueueReplacement(previous: PlaybackStatePersistenceSnapshot?): Boolean =
        previous == null || queue.playlist !== previous.queue.playlist ||
            (restorePlaylist !== previous.restorePlaylist && restorePlaylist != previous.restorePlaylist)

    fun toPersistedState(): PersistedState = PersistedState(
        playlist = queue.playlist.indices.map(::persistedSong),
        index = queue.currentIndex,
        shuffleRestorePlaylist = restorePlaylist?.map(::persistedSongBeforeShuffle),
        shuffleRestoreIndex = shuffleRestoreIndex
    ).withPlaybackState(playback)

    // 仅保存当前歌曲的内嵌歌词，避免反复序列化整队长文本
    private fun persistedSong(index: Int): PersistedSongItem =
        SongLabels.original(queue.playlist[index]).toPersistedSongItem(includeLyrics = index == queue.currentIndex)

    private fun persistedSongBeforeShuffle(song: SongItem): PersistedSongItem =
        SongLabels.original(song).toPersistedSongItem(includeLyrics = currentSong?.sameIdentityAs(song) == true)

    /**
     * 队列还是那么长，只有少数几首换了内容时，返回要重写的几行；改得多时返回 null，整个重写
     *
     * 起播时补上本地文件里的歌名和歌词只改一首歌，几千首的队列不能为它删光重写。
     * [written] 是上次写队列时的现场：歌词只跟着当前歌曲存，那时的当前歌曲也要重写，否则放过的歌都会留下歌词
     */
    fun changedSongsSince(written: PlaybackStatePersistenceSnapshot): List<PersistedQueueSong>? {
        val songs = queue.playlist
        val songsBeforeShuffle = restorePlaylist.orEmpty()
        val changed = changedPositions(songs, written.queue.playlist) {
            it == queue.currentIndex || it == written.queue.currentIndex
        } ?: return null
        // 随机前的顺序里按歌认，同一首歌排了几次时每一份都存着歌词
        val withLyrics = setOfNotNull(currentSong, written.currentSong)
        val changedBeforeShuffle = changedPositions(songsBeforeShuffle, written.restorePlaylist.orEmpty()) { position ->
            withLyrics.any { it.sameIdentityAs(songsBeforeShuffle[position]) }
        } ?: return null
        if ((changed.size + changedBeforeShuffle.size) * 2 > songs.size + songsBeforeShuffle.size) return null
        return changed.map { PersistedQueueSong(beforeShuffle = false, it, persistedSong(it)) } +
            changedBeforeShuffle.map { PersistedQueueSong(beforeShuffle = true, it, persistedSongBeforeShuffle(songsBeforeShuffle[it])) }
    }

    private fun changedPositions(now: List<SongItem>, before: List<SongItem>, hasLyrics: (Int) -> Boolean): List<Int>? =
        if (now.size != before.size) null else now.indices.filter { now[it] !== before[it] || hasLyrics(it) }
}
