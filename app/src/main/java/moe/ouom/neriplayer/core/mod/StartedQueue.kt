package moe.ouom.neriplayer.core.mod

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

/** 认出模组自己放的队列。它不再拿去问模组怎么排，不然会没完没了 */
internal class StartedQueue {
    @Volatile
    private var keys: Set<String>? = null

    /** [play] 返回有没有真的放起来。没有放起来就不会有对应的播放命令，记号留着会认错用户之后点的歌单 */
    inline fun start(songs: List<SongItem>, play: () -> Boolean) {
        // 播放命令在 play 里面就发出去了，记号要先做好
        mark(songs)
        if (!play()) forget()
    }

    /** 只认一次，用户之后再点同一个歌单仍然算用户点的 */
    fun take(songs: List<SongItem>): Boolean {
        val started = keys ?: return false
        forget()
        return keysOf(songs) == started
    }

    fun mark(songs: List<SongItem>) {
        keys = keysOf(songs)
    }

    fun forget() {
        keys = null
    }

    private fun keysOf(songs: List<SongItem>) = songs.mapTo(HashSet(), SongItem::stableKey)
}
