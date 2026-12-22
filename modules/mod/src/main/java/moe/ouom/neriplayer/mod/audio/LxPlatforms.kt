package moe.ouom.neriplayer.mod.audio

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.BundledMods

/**
 * 洛雪支持的平台里，应用能搜到歌的那几个。[id] 是脚本里使用的缩写
 *
 * 酷我（kw）和咪咕（mg）没有可用的搜索，既找不到歌，也对不上编号
 */
enum class LxPlatform(val id: String) {
    QQMusic("tx"),
    Kugou("kg"),
    NetEase("wy");

    /** 在探索页里当作一个音源，排序和模组音源记在一起 */
    val sourceId: String get() = "${BundledMods.LX_HOST}/$id"

    companion object {
        fun find(id: String): LxPlatform? = entries.firstOrNull { it.id == id }

        fun ofSource(sourceId: String): LxPlatform? = entries.firstOrNull { it.sourceId == sourceId }
    }
}

/** 一首歌在某个平台上的编号，字段的含义与洛雪脚本收到的一致 */
@Serializable
data class LxSongId(
    val songmid: String,
    val albumId: String = "",
    /** QQ 音乐的数字编号 */
    val songId: String? = null,
    /** QQ 音乐的文件编号和专辑编号 */
    val mediaMid: String? = null,
    val albumMid: String? = null,
    /** 酷狗的文件编号，以及不同音质各自的文件 */
    val hash: String? = null,
    val hashes: Map<String, String> = emptyMap(),
    val albumAudioId: String? = null
)

/** 应用自己的搜索能力，由宿主实现。联网失败抛 IOException */
interface LxPlatforms {
    /** 按歌名、歌手和时长找同一首歌；找不到有把握的结果时返回 null */
    suspend fun find(platform: LxPlatform, song: SongItem): LxSongId?

    /** 一页搜索结果，[page] 从 1 开始，翻到头返回空列表 */
    suspend fun search(platform: LxPlatform, query: String, page: Int): List<SongItem>

    suspend fun lyrics(platform: LxPlatform, id: LxSongId, song: SongItem): ModLyrics?
}

/**
 * 从探索页搜到的 QQ 音乐、酷狗歌曲
 *
 * 归洛雪音源所有，不绑定某个脚本：换一个脚本以后，歌单里存下的歌照样能放
 */
data class LxSongRef(val platform: LxPlatform, val id: LxSongId) {
    private val modSong get() = ModSongRef(BundledMods.LX_HOST, "${platform.id}:${json.encodeToString(LxSongId.serializer(), id)}")

    fun song(title: String, artist: String, album: String, durationMs: Long, coverUrl: String?): SongItem {
        val ref = modSong
        return SongItem(
            id = ref.numericId,
            name = title,
            artist = artist,
            album = album,
            albumId = 0L,
            durationMs = durationMs,
            coverUrl = coverUrl,
            mediaUri = ref.mediaUri,
            channelId = ModSongRef.CHANNEL,
            audioId = ref.audioId
        )
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun from(song: SongItem): LxSongRef? {
            val key = ModSongRef.from(song)?.takeIf { it.modId == BundledMods.LX_HOST }?.songId ?: return null
            val platform = LxPlatform.find(key.substringBefore(':')) ?: return null
            return try {
                LxSongRef(platform, json.decodeFromString(LxSongId.serializer(), key.substringAfter(':')))
            } catch (_: SerializationException) {
                null
            }
        }
    }
}
