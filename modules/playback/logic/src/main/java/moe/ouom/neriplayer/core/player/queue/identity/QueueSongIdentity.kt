package moe.ouom.neriplayer.core.player.queue.identity
import moe.ouom.neriplayer.data.model.SongItem

interface QueueSongIdentity {
    fun stableKey(song: SongItem): String

    // 本地歌曲可能通过不同引用指向同一来源，不能用 key 相等代替
    fun sameIdentity(song: SongItem, other: SongItem?): Boolean

    /** 不仅是同一首歌，还是同一份，例如都是在线版，或者都是同一个下载好的文件 */
    fun isSameCopy(song: SongItem, other: SongItem): Boolean = sameIdentity(song, other)

    /** 两首歌只要有一个 key 相同就是同一首，结论必须与 [sameIdentity] 一致，供一次比对很多首歌时建索引 */
    fun matchKeys(song: SongItem): Set<String>
}
