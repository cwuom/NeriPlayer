package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType

/**
 * 播放和下载时问一声模组
 *
 * 没有模组过问时，[asksBeforePlay] 这一类只读内存里的标记。
 * 模组没有按时回答、出了错，都当作允许或者没有改
 */
interface ModGate {
    val asksBeforePlay: Boolean
    val asksBeforeDownload: Boolean

    suspend fun mayPlay(song: SongItem): Boolean
    suspend fun mayDownload(song: SongItem): Boolean

    /** 一首歌已经下载完，可以离线播放了 */
    fun downloaded(song: SongItem)

    val choosesQuality: Boolean get() = false
    val asksAfterFailure: Boolean get() = false
    val changesTags: Boolean get() = false
    val asksWhenLimited: Boolean get() = false

    /** 这首歌用什么音质放。[preferred] 和回答都是网易云的档位键，null 表示照用户的设置 */
    suspend fun quality(song: SongItem, preferred: String, network: TrafficNetworkType): String? = null

    /** 这首歌放不了。[attempt] 是连着第几次，null 表示照应用原来的办法 */
    suspend fun recover(song: SongItem, failure: ModFailure, attempt: Int): ModRecovery? = null

    /** 只有试听，或者来源不让放。null 表示照应用原来的办法 */
    suspend fun limited(song: SongItem, limit: PlaybackLimit): ModLimitAnswer? = null

    /** 写进下载文件的歌名和歌手。没有改动时返回同一个对象 */
    suspend fun tagged(song: SongItem): SongItem = song
}
