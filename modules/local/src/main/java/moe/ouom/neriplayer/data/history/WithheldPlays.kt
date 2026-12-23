package moe.ouom.neriplayer.data.history

import moe.ouom.neriplayer.data.model.SongIdentity

/** 不进最近播放的歌，还没定下来的也先算在内。只和正在放的、刚放完的几首有关，不用记很多 */
internal class WithheldPlays {
    private class Play(val number: Long, var positionMs: Long = 0L)

    private val plays = LinkedHashMap<SongIdentity, Play>()
    private var count = 0L

    /** 返回这一次播放的编号 */
    @Synchronized
    fun add(song: SongIdentity): Long {
        plays -= song
        plays[song] = Play(++count)
        if (plays.size > MAX_SONGS) plays -= plays.keys.first()
        return count
    }

    /**
     * 编号为 [play] 的那一次可以记下了，返回等的时候放到了哪里。没有编号时是直接记下的
     *
     * 后来又放了一次的话，那一次还没有定，照旧算在内
     */
    @Synchronized
    fun release(song: SongIdentity, play: Long? = null): Long {
        val held = plays[song] ?: return 0L
        if (play == null || play == held.number) plays -= song
        return held.positionMs
    }

    /** 记下放到了哪里，准许以后一起写进去 */
    @Synchronized
    fun keep(song: SongIdentity, positionMs: Long) {
        plays[song]?.positionMs = positionMs
    }

    @Synchronized
    operator fun contains(song: SongIdentity): Boolean = song in plays

    private companion object {
        const val MAX_SONGS = 32
    }
}
