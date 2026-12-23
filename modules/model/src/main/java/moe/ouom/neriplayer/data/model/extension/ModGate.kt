package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 播放和下载开始之前问一声模组
 *
 * 没有模组过问时，[asksBeforePlay] 和 [asksBeforeDownload] 只读内存里的标记。
 * 模组没有按时回答、出了错，都当作允许
 */
interface ModGate {
    val asksBeforePlay: Boolean
    val asksBeforeDownload: Boolean

    suspend fun mayPlay(song: SongItem): Boolean
    suspend fun mayDownload(song: SongItem): Boolean

    /** 一首歌已经下载完，可以离线播放了 */
    fun downloaded(song: SongItem)
}
