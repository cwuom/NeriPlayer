package moe.ouom.neriplayer.data.history

import moe.ouom.neriplayer.data.model.SongIdentity

/** 不进最近播放的歌，还没定下来的也先算在内。只和正在放的、刚放完的几首有关，不用记很多 */
internal class WithheldPlays {
    private val songs = LinkedHashSet<SongIdentity>()

    @Synchronized
    fun add(song: SongIdentity) {
        songs -= song
        songs += song
        if (songs.size > MAX_SONGS) songs -= songs.first()
    }

    @Synchronized
    fun remove(song: SongIdentity) {
        songs -= song
    }

    @Synchronized
    operator fun contains(song: SongIdentity): Boolean = song in songs

    private companion object {
        const val MAX_SONGS = 32
    }
}
