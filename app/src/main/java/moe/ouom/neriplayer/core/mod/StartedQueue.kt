package moe.ouom.neriplayer.core.mod

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

/** 认出模组自己放的队列。它不再拿去问模组怎么排，不然会没完没了 */
internal class StartedQueue {
    @Volatile
    private var keys: Set<String>? = null

    /** 只认一次，用户之后再点同一个歌单仍然算用户点的 */
    fun take(songs: List<SongItem>): Boolean {
        val started = keys ?: return false
        forget()
        return keysOf(songs) == started
    }

    /** 真的要放起来时才能做记号，播放命令随后就发出去。没有放起来的留着记号，会认错用户之后点的歌单 */
    fun mark(songs: List<SongItem>) {
        keys = keysOf(songs)
    }

    fun forget() {
        keys = null
    }

    private fun keysOf(songs: List<SongItem>) = songs.mapTo(HashSet(), SongItem::stableKey)
}
