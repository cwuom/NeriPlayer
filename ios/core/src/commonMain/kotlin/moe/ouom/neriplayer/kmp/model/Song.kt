package moe.ouom.neriplayer.kmp.model

import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class Platform { LOCAL, NETEASE, BILIBILI, YOUTUBE, SUBSONIC, MOD }

@Serializable
data class ArtistRef(val id: String, val name: String)

/** 标题旁边的小标签，文字由模组定。[tone] 是主题里的颜色，认不出来时按普通的画 */
@Serializable
data class SongBadge(val text: String, val tone: String? = null)

internal fun albumPosition(disc: Int?, track: Int?): Int = track?.takeIf { it > 0 }?.let { (disc ?: 1).coerceIn(1, 99) * 1000 + it.coerceAtMost(999) } ?: 0

/**
 * 一首可以播放的歌。
 *
 * [key] 是全局唯一标识，歌单、历史、下载和缓存都按它对应，格式为 `平台:平台内标识`
 */
@Serializable
data class Song(
    val platform: Platform,
    /** 平台内的歌曲标识；B 站是 bvid，服务器歌曲是 `账号标识/歌曲标识`，模组歌曲是和安卓一样的 `v1:模组标识:歌曲标识` */
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0,
    val coverUrl: String? = null,
    val artists: List<ArtistRef> = emptyList(),
    val albumId: String? = null,
    /** B 站分 P 的 cid，0 表示还没查 */
    val partId: Long = 0,
    /** 本地歌曲相对于应用文稿目录的路径，沙盒路径会变，所以不存绝对路径 */
    val relativePath: String? = null,
    /** 译名或副标题 */
    val subtitle: String? = null,
    /** 平台标记的会员歌曲，只用来显示角标 */
    val requiresMembership: Boolean = false,
    /** 在专辑里的位置，碟号乘一千加曲目号；不知道时为 0 */
    val albumPosition: Int = 0,
    val badges: List<SongBadge> = emptyList(),
    /** 这首歌现在放不了的原因，由模组写给用户看。能放时为空 */
    val blockedReason: String? = null
) {
    /** 列表、队列和收藏到处拿它比对，一次就是上千首，每次现拼很慢 */
    @Transient
    val key: String = when (platform) {
        Platform.LOCAL -> "local:$id"
        Platform.NETEASE -> "netease:$id"
        Platform.BILIBILI -> if (partId > 0) "bili:$id:$partId" else "bili:$id"
        Platform.YOUTUBE -> "youtube:$id"
        Platform.SUBSONIC -> "subsonic:$id"
        Platform.MOD -> "mod:$id"
    }

    /** 在局域网里跟着别人的手机听的歌，这台设备上没有，不能收藏、下载，也不进历史 */
    val isBorrowed: Boolean get() = platform == Platform.LOCAL && id.startsWith(BORROWED)

    /** 音乐服务器上存的网络电台，没有结尾，不能拖动、下载和评分。[id] 是 `radio:账号标识/电台标识` */
    val isStation: Boolean get() = platform == Platform.SUBSONIC && id.startsWith(STATION)

    /** 可能是网易云播客的一期。歌单里存的歌不带歌手编号，同步来的老数据连专辑编号也没有，这些要问过网易云才知道 */
    internal val mayBeEpisode: Boolean
        get() = platform == Platform.NETEASE && (!hasCatalogNumber || album.startsWith(EPISODE_ALBUM))

    /** 平台没给编号时写的是 0，不能当成曲库里有这个歌手 */
    private val hasCatalogNumber: Boolean get() = (listOf(albumId) + artists.map { it.id }).any { (it?.toLongOrNull() ?: 0L) > 0L }

    /** 看样子就是网易云播客的一期：没有专辑和歌手的编号，两处都写着播客的名字。规则和安卓的 neteasePodcastNameOrNull 一致 */
    val isEpisode: Boolean
        get() = mayBeEpisode && (album.isNotBlank() && album == artist || album.startsWith(EPISODE_ALBUM))

    /**
     * B 站的单 P 视频，一个写着是哪一 P、一个没写。断网时问不了有几 P，先看长度：和整个视频一样长。
     * 以后又加的一 P 可能碰巧也这么长，取消收藏、删下载都靠它认，所以写着编号的那个还得真是唯一的一 P
     */
    fun isSameVideo(other: Song): Boolean = platform == Platform.BILIBILI && platform == other.platform && id == other.id &&
        (partId == 0L) != (other.partId == 0L) && durationMs > 0 && other.durationMs > 0 && abs(durationMs - other.durationMs) <= SAME_LENGTH_MS &&
        if (partId > 0) isOnlyPartOf(other) else other.isOnlyPartOf(this)

    /** 多 P 里的一段，专辑写着视频的名字。同步来的没有专辑也没有 UP 主，那就看歌名：多 P 的用的是那一段自己的名字 */
    private fun isOnlyPartOf(video: Song): Boolean = album.isBlank() && (artists.isNotEmpty() || title == video.title)

    /** 能不能放进网易云的歌单。播客的一期不是曲库里的歌 */
    val fitsNeteasePlaylist: Boolean get() = platform == Platform.NETEASE && !isEpisode

    companion object {
        internal const val BORROWED = "lan-session:"
        internal const val STATION = "radio:"

        private const val SAME_LENGTH_MS = 2_000L

        /** 网易云的歌曲详情里，单集的专辑名用它开头 */
        private const val EPISODE_ALBUM = "[DJ节目]"
    }
}

@Serializable
enum class CollectionKind {
    PLAYLIST, ALBUM, ARTIST, VIDEO, FAVORITE_FOLDER, CHART,
    /** B 站的合集、系列和稍后再看 */
    SEASON, SERIES, WATCH_LATER,
    /** 网易云的云盘 */
    CLOUD_DRIVE,
    /** 歌手或频道的某一栏：全部专辑、全部合集。YouTube 的 [CollectionRef.ownerId] 是这一栏的参数 */
    CREATOR_ITEMS,
    /** 音乐服务器上的一个流派，编号就是流派名 */
    GENRE,
    /** 网易云的一档播客，里面每一期是一首歌 */
    PODCAST
}

/** 歌单、专辑、歌手、收藏夹在列表里的样子，点进去再按 [kind] 取详情 */
@Serializable
data class CollectionRef(
    val platform: Platform,
    val kind: CollectionKind,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val coverUrl: String? = null,
    val trackCount: Int = 0,
    val playCount: Long = 0,
    /** 榜单卡片上预览的前几首，格式为 `歌名 - 歌手` */
    val highlights: List<String> = emptyList(),
    /** B 站合集和别人的收藏夹要连同主人的编号才能取到内容，其余为空 */
    val ownerId: String = "",
    /** 模组和音乐服务器的歌单能不能加歌、移歌，别人的歌单只能听。其他平台的歌单不看这一项 */
    val isEditable: Boolean = false,
    /** 音乐服务器的歌单是否对其他用户公开 */
    val isPublic: Boolean = false
) {
    /** 网易云的排行榜就是歌单，收藏后读回来也是歌单，要认得出是同一个 */
    val key: String get() {
        val isNeteaseChart = platform == Platform.NETEASE && kind == CollectionKind.CHART
        return "$platform:${if (isNeteaseChart) CollectionKind.PLAYLIST else kind}:$id"
    }
}

data class CollectionDetail(
    val ref: CollectionRef,
    val description: String = "",
    val songs: List<Song> = emptyList(),
    /** 歌手和频道页上除歌曲以外的内容 */
    val sections: List<DetailSection> = emptyList(),
    /** 不为空时 [songs] 后面还有，带着它去取下一页 */
    val next: String? = null,
    /** 完整的歌曲列表在另一个页面上，[songs] 只是其中几首 */
    val allSongs: CollectionRef? = null,
    /** 粉丝数，不知道时为 0 */
    val followers: Long = 0,
    /** 登录的账号有没有订阅这档播客 */
    val isSubscribed: Boolean = false,
    /** 播客每一期的发布时间和收听次数，键是 [Song.key] */
    val episodes: Map<String, EpisodeFacts> = emptyMap()
)

/** 播客里的一期，[publishedAt] 是毫秒时间戳，不知道的都是 0 */
data class EpisodeFacts(val publishedAt: Long, val plays: Long)

enum class SectionKind { ALBUMS, SEASONS, SONGS, ARTISTS, PLAYLISTS, OTHER }

/** 歌手页里的一栏；[title] 只有 [SectionKind.OTHER] 才有，由平台给出 */
data class DetailSection(
    val kind: SectionKind,
    val collections: List<CollectionRef> = emptyList(),
    val songs: List<Song> = emptyList(),
    val title: String = "",
    /** 查看全部时打开的页面 */
    val more: CollectionRef? = null
)

/** 平台首页的几排推荐 */
data class FeedPage(
    val sections: List<DetailSection>,
    /** 取后面几排的游标 */
    val next: String? = null,
    /** 一排都没有时平台说的原因，原文照搬 */
    val notice: String? = null
)

@Serializable
data class Shelf(
    val id: ShelfId,
    val collections: List<CollectionRef> = emptyList(),
    val songs: List<Song> = emptyList(),
    /** 每首歌的推荐理由，键是 [Song.key] */
    val notes: Map<String, String> = emptyMap()
)

@Serializable
enum class ShelfId {
    DAILY_SONGS, DAILY_PLAYLISTS, RECOMMENDED_PLAYLISTS, LATEST_SONGS, LATEST_ALBUMS, HOT_ARTISTS, CHARTS,
    SOARING_SONGS, PRIVATE_RADAR, RADAR_PLAYLISTS, SELECTED_PLAYLISTS, BILI_HOT, BILI_CHARTS, HOT_SONGS, NEW_SONGS, SERVER_RECENT, SERVER_RANDOM,
    YOUTUBE_PICKS, PODCASTS, HOT_PODCASTS
}

data class HotSearch(val word: String, val note: String, val isRising: Boolean)

enum class SearchKind { SONGS, VIDEOS, PLAYLISTS, ALBUMS, ARTISTS, PODCASTS }

data class SearchPage(
    val songs: List<Song> = emptyList(),
    val collections: List<CollectionRef> = emptyList(),
    val hasMore: Boolean = false,
    /** 下一页要带回来的游标；按页码翻页的平台为 null */
    val cursor: String? = null,
    /** 同 [CollectionDetail.episodes] */
    val episodes: Map<String, EpisodeFacts> = emptyMap()
)

/**
 * 三个平台共用一把尺子，从低到高。每个平台只有其中几档，见 [options]。
 *
 * 名字会存进设置和下载记录，不能改
 */
enum class AudioQuality {
    LOW, STANDARD, HIGHER, HIGH, LOSSLESS, HIRES, SURROUND, IMMERSIVE, MASTER, DOLBY;

    /** 平台没有这一档时，用它有的里面不超过这一档的最高一档 */
    fun fit(platform: Platform): AudioQuality = options(platform).let { list -> list.lastOrNull { it <= this } ?: list.firstOrNull() ?: this }

    /** 平台接口里的写法，和安卓一致 */
    internal fun key(platform: Platform): String = keys(platform)[fit(platform)] ?: name.lowercase()

    companion object {
        fun fromName(name: String?): AudioQuality = entries.firstOrNull { it.name == name } ?: HIGH

        /** 这个平台能选的档位，从低到高。B 站那种封装的杜比全景声系统播放器解不了，选了也放不出来，不列 */
        fun options(platform: Platform): List<AudioQuality> = keys(platform).keys.filter { it != DOLBY }

        internal fun fromKey(platform: Platform, key: String): AudioQuality? = keys(platform).entries.firstOrNull { it.value == key }?.key

        private fun keys(platform: Platform): Map<AudioQuality, String> = when (platform) {
            Platform.NETEASE -> NETEASE
            Platform.BILIBILI -> BILIBILI
            Platform.YOUTUBE -> YOUTUBE
            Platform.LOCAL, Platform.SUBSONIC, Platform.MOD -> emptyMap()
        }

        private val NETEASE = linkedMapOf(
            STANDARD to "standard", HIGHER to "higher", HIGH to "exhigh", LOSSLESS to "lossless", HIRES to "hires",
            SURROUND to "jyeffect", IMMERSIVE to "sky", MASTER to "jymaster"
        )
        private val BILIBILI = linkedMapOf(
            LOW to "low", STANDARD to "medium", HIGH to "high", LOSSLESS to "lossless", HIRES to "hires", DOLBY to "dolby"
        )
        private val YOUTUBE = linkedMapOf(LOW to "low", STANDARD to "medium", HIGH to "high", LOSSLESS to "very_high")
    }
}

/** 解析出来的可播放地址 */
data class ResolvedStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val fileExtension: String = "mp3",
    val contentLength: Long = 0,
    val bitrateKbps: Int = 0,
    /** 内容不变时保持不变，换音质就换键，流缓存按它命中 */
    val cacheKey: String,
    val isLocalFile: Boolean = false,
    /** 流缓存里有完整的一份，这里没有能联网的地址 */
    val isKept: Boolean = false,
    /** 平台只给了试听片段 */
    val isPreview: Boolean = false,
    val quality: AudioQuality? = null,
    /** 模组自己的档位和它叫什么，用通用档位时为空 */
    val levelId: String? = null,
    val levelName: String? = null,
    val resolvedAtMs: Long = 0,
    /** 实际在放的哔哩哔哩视频和分 P，其他平台为空 */
    val videoId: String? = null,
    val videoPart: Long = 0,
    /** 原平台放不了、换成了这个平台的声音 */
    val replacement: Platform? = null,
    /** 一起听时用的是房主给的地址，这里留着原文，用来认出它 */
    val roomUrl: String? = null,
    /** 没有结尾的直播流，播放器自己连，不经过流缓存 */
    val isLive: Boolean = false
) {
    /** 声音已经在这台设备上，地址给别人也没有用 */
    val isOnDevice: Boolean get() = isLocalFile || isKept
}
