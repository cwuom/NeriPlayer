package moe.ouom.neriplayer.data.model.extension

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

/** 模组给出的一个播放地址。请求头由网络层按地址补上，不经过播放器 */
data class ModStream(
    val url: String,
    val candidateUrls: List<String> = emptyList(),
    /** [url] 和 [candidateUrls] 里只是播放列表的那些，真正的声音在它们列出的分片里 */
    val playlistUrls: Set<String> = emptySet(),
    val mimeType: String? = null,
    val durationMs: Long? = null,
    val quality: String,
    val sourceName: String,
    val cacheKey: String,
    /** 音频的来路。缓存到一半换了来路，前后两段不是同一个文件，不能拼起来 */
    val origin: String
) {
    fun audioInfo() = PlaybackAudioInfo(
        source = PlaybackAudioSource.MOD,
        qualityKey = quality,
        mimeType = mimeType,
        sourceName = sourceName
    )
}

/** 歌曲所属的模组没有安装，或者被停用、收回了音源权限 */
class ModUnavailableException : IOException("mod is not available")

data class ModLyrics(
    val lyric: String,
    val translated: String? = null,
    val romanized: String? = null
)

enum class ModLyricKind(val id: String) {
    Original("original"),
    Translation("translation"),
    Romanization("romanization")
}

/**
 * 播放和下载看到的模组能力
 *
 * 没有模组参与时，[canReplace] 和 [changesLyrics] 只读内存里的标记，不启动任何东西
 */
interface ModAudioProvider {
    /** 模组的安装、开关或授权变化时递增，预取用它判断旧结论还算不算数 */
    val revision: Int
    val changesLyrics: Boolean

    /** 取模组自己的歌，[quality] 是应用当前的网易云音质档位；失败抛 IOException，信息可以给用户看 */
    suspend fun resolve(song: SongItem, quality: String): ModStream

    fun canReplace(song: SongItem, unavailable: Boolean): Boolean

    /** 给平台歌曲换源。[unavailable] 为 false 表示平台还没试过，为 true 表示平台放不了 */
    suspend fun replace(song: SongItem, quality: String, unavailable: Boolean): ModStream?

    suspend fun lyrics(song: SongItem): ModLyrics?

    /** 返回 null 表示保持原样 */
    suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String?
}
