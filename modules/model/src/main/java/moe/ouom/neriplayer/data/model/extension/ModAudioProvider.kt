package moe.ouom.neriplayer.data.model.extension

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
    val origin: String,
    /** 不为空时这只是一段试听，不能当成整首歌缓存或下载 */
    val preview: ModPreview? = null,
    val notice: String? = null,
    val action: ModAction? = null,
    /** 这首歌能换的档位，低的在前 */
    val choices: List<ModLevelOption> = emptyList(),
    val file: ModFileInfo = ModFileInfo(),
    val format: ModAudioFormat = ModAudioFormat()
) {
    fun audioInfo() = PlaybackAudioInfo(
        source = PlaybackAudioSource.MOD,
        qualityKey = quality,
        qualityLabel = choices.firstOrNull { it.key == quality }?.title,
        codecLabel = format.codec,
        mimeType = mimeType,
        bitrateKbps = format.bitrateKbps,
        sampleRateHz = format.sampleRateHz,
        bitDepth = format.bitDepth,
        sourceName = sourceName,
        limit = preview?.let { PlaybackLimit(PlaybackLimit.Kind.Preview, message = notice, preview = it) }
    )
}

/**
 * 模组知道的文件信息，写错了会让下好的文件通不过核对，所以都可以不写
 *
 * [id] 说明是哪一个文件：地址换了、编号没变，下到一半的就能接着下
 */
data class ModFileInfo(
    val id: String? = null, val size: Long? = null, val md5: String? = null,
    /** 地址还能用多久 */
    val expiresInMs: Long? = null
)

data class ModAudioFormat(
    val codec: String? = null, val bitrateKbps: Int? = null, val sampleRateHz: Int? = null, val bitDepth: Int? = null
)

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

    /**
     * 取模组自己的歌，[quality] 是 [qualityFor] 给出的键
     *
     * 模组不让放时抛 [ModSongRefusedException]，连不上时抛 [ModNetworkException]，其他失败也都是 IOException，信息可以给用户看
     */
    suspend fun resolve(song: SongItem, quality: String, request: ModUrlRequest = ModUrlRequest()): ModStream

    /** 这首模组歌曲现在该用哪一档。用户没有为这个模组单独选过时就是 [general]，也就是应用的网易云音质档位。只读内存 */
    fun qualityFor(song: SongItem, general: String, use: ModQualityUse): String = general

    /** 这首歌所属的模组有哪些档位可以挑，[general] 和 [use] 同 [qualityFor]。没得挑或者模组没在运行时是 null。应用刚启动时会等模组读完 */
    suspend fun levelsFor(song: SongItem, general: String, use: ModQualityUse): ModSourceLevels? = null

    /** 用户在播放页上给这首歌所属的模组换了一档，以后都用它 */
    fun chooseQuality(song: SongItem, key: String, use: ModQualityUse) = Unit

    /** 除了 [quality] 以外这首模组歌曲还可能按哪些键存着，先往下排再往上排。只读内存 */
    fun otherCacheKeys(song: SongItem, quality: String): List<String> = emptyList()

    /** 模组在用户自己的网络里时，手机没连上互联网也放得出来 */
    fun worksOffline(song: SongItem): Boolean = false

    fun canReplace(song: SongItem, unavailable: Boolean): Boolean

    /** 给平台歌曲换源。[unavailable] 为 false 表示平台还没试过，为 true 表示平台放不了 */
    suspend fun replace(song: SongItem, quality: String, unavailable: Boolean): ModStream?

    suspend fun lyrics(song: SongItem): ModLyrics?

    /** 返回 null 表示保持原样 */
    suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String?
}
