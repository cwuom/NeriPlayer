package moe.ouom.neriplayer.core.player.mods

import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PreferredQualityKeys
import moe.ouom.neriplayer.data.model.playback.forSource
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong

/** 模组只认识网易云的档位名，另外两个平台的换成最接近的 */
fun modQualityLevel(source: PlaybackAudioSource, key: String): String = when {
    source == PlaybackAudioSource.NETEASE -> key
    key == "low" -> "standard"
    key == "medium" || key == "high" || key == "very_high" -> "exhigh"
    key == "dolby" -> "hires"
    else -> key
}

/**
 * 模组给正在放的这首歌选的音质
 *
 * 每次开始放歌时问一次，到下一首开始之前都有效，断线重连用的也是它。用户在这期间自己换了音质，就听用户的
 */
internal class ModQualityChoice(private val gate: () -> ModGate?) {
    private class Choice(val keys: PreferredQualityKeys, val settings: PreferredQualityKeys)

    @Volatile
    private var choice: Choice? = null

    /** [settings] 是用户的设置，[usual] 是照设置会用的音质，它还看是不是在用流量 */
    suspend fun choose(
        song: SongItem, asks: Boolean, settings: PreferredQualityKeys, usual: (PlaybackAudioSource) -> String, network: () -> TrafficNetworkType
    ) {
        choice = null
        val gate = gate()?.takeIf { asks && it.choosesQuality } ?: return
        // 手机里的文件和自建服务器上的歌只有一种音质，没有什么可选
        if (song.isLocalSong() || song.isServerSong()) return
        val source = sourceOf(song)
        choice = gate.quality(song, modQualityLevel(source, usual(source)), network())?.let { Choice(keysOf(it), settings) }
    }

    /** 没有模组选过时是 null，选过以后停用或者收回了权限也不再算数 */
    fun keyFor(source: PlaybackAudioSource, settings: PreferredQualityKeys): String? =
        choice?.takeIf { it.settings == settings && gate()?.choosesQuality == true }?.keys?.forSource(source)

    /** 用户自己选了音质。返回刚才用的是不是模组选的 */
    fun forget(): Boolean = (choice != null).also { choice = null }

    companion object {
        private fun sourceOf(song: SongItem): PlaybackAudioSource = when {
            isYouTubeMusicSong(song) -> PlaybackAudioSource.YOUTUBE_MUSIC
            PlaybackMediaItemFactory.isBiliSource(song) -> PlaybackAudioSource.BILIBILI
            else -> PlaybackAudioSource.NETEASE
        }

        internal fun keysOf(level: String): PreferredQualityKeys = when (level) {
            "standard" -> PreferredQualityKeys(level, youtube = "low", bili = "low")
            "lossless", "hires" -> PreferredQualityKeys(level, youtube = "very_high", bili = level)
            else -> PreferredQualityKeys(level, youtube = "high", bili = "high")
        }
    }
}
