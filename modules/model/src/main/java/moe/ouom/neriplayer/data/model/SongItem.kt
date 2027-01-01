package moe.ouom.neriplayer.data.model

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import android.os.Parcelable
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.heartbeat.canonicalSongKeyOrNull
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

@Parcelize
data class SongItem(
    val id: Long,
    val name: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val coverUrl: String?,
    val mediaUri: String? = null,
    val matchedLyric: String? = null,
    val matchedTranslatedLyric: String? = null,
    val matchedLyricSource: MusicPlatform? = null,
    val matchedSongId: String? = null,
    val userLyricOffsetMs: Long = 0L,
    val customCoverUrl: String? = null,
    val customName: String? = null,
    val customArtist: String? = null,
    val originalName: String? = null,
    val originalArtist: String? = null,
    val originalCoverUrl: String? = null,
    val originalLyric: String? = null,
    val originalTranslatedLyric: String? = null,
    val localFileName: String? = null,
    val localFilePath: String? = null,
    val channelId: String? = null,
    val audioId: String? = null,
    val subAudioId: String? = null,
    val playlistContextId: String? = null,
    val sourceStableKey: String? = null,
    val streamUrl: String? = null,
    val neteaseArtists: List<NeteaseArtistSummary>? = emptyList(),
    val addedAt: Long = 0L,
    val syncMembershipTokens: List<SyncCausalToken>? = emptyList(),
    val matchedRomanizedLyric: String? = null,
    val originalRomanizedLyric: String? = null,
    // logical creation time survives directory migration and provider renames
    val logicalCreatedAtMs: Long? = null,
    val createdAtSource: String? = null,
    val createdAtConfidence: String? = null,
    // playlist membership time is separate from the source file creation time
    val membershipAddedAtMs: Long? = null,
    // 保留迁移前的文件修改时间，复制后的 Provider 时间不能重排原有歌曲
    val sourceModifiedAtMs: Long? = null,
    val lyricSyncRevision: Long = 0L,
    // null 表示旧数据尚未区分用户修改与网络缓存
    val lyricSyncEdited: Boolean? = null,
    // 记录用户显式扫描选中的文件，不能由远端身份或侧载元数据推断
    val explicitLocalSourceReference: String? = null,
    val youtubeContentLabel: YouTubeContentLabel? = null,
    /** 模组音源附带的歌手、专辑编号和小标签，其他来源的歌没有 */
    val modInfo: ModSongInfo? = null,
    /** 平台提供的译名或别名，仅用于展示，不参与歌曲匹配。 */
    val subtitle: String? = null
) : Parcelable {
    @IgnoredOnParcel
    @Transient
    private var knownIdentity: SongIdentity? = null

    @IgnoredOnParcel
    @Transient
    private var knownStableKey: String? = null

    /**
     * 身份由上面这些不可变字段推出，同一个对象只需推一次
     *
     * 列表的行键、收藏和下载标记都要用它，长歌单一次刷新会问上几千首；服务器和 YouTube 的歌
     * 每推一次还要解析地址、算摘要。[copy] 得到的是新对象，会按新字段重新推
     */
    fun identityOnce(resolve: (SongItem) -> SongIdentity): SongIdentity =
        knownIdentity ?: resolve(this).also { knownIdentity = it }

    /** 与 [identityOnce] 相同，记住的是拼好的字符串 */
    fun stableKeyOnce(resolve: (SongItem) -> SongIdentity): String =
        knownStableKey ?: identityOnce(resolve).stableKey().also { knownStableKey = it }

    /**
     * 播放渠道短标识，用于拼身份键（`bili:123`、`netease:123` 等）。
     *
     * 必须按渠道的**取值**判断，不能按「有没有值」判断：网易云歌曲的 `channelId`
     * 也是非空的（值为 `netease`），按存在性判断会把它们全当成 B 站，
     * 于是 bvid 恰好等于网易云歌曲 id 时两者身份相同，跳过降权、不喜欢名单、
     * 队列排除会互相串。
     */
    fun playbackSourceKey(): String {
        when (channelId?.trim()) {
            ListenTogetherChannels.BILIBILI -> return "bili"
            ListenTogetherChannels.YOUTUBE_MUSIC -> return "youtube"
            ListenTogetherChannels.NETEASE -> return "netease"
            ListenTogetherChannels.LOCAL -> return "local"
        }
        // 老数据可能没有 channelId，只能靠平台明细字段回推；统计页、热门歌单重放的网易云歌
        // 只剩专辑来源标签，不认它就会被当成本地歌，丢掉百科、心动和不喜欢入口
        if (!neteaseArtists.isNullOrEmpty()) return "netease"
        if (album.startsWith(SongSourceTags.NETEASE)) return "netease"
        if (album.startsWith(SongSourceTags.BILIBILI)) return "bili"
        return "local"
    }

    /** 稳定键换算成「播放来源:数字id」，认不出格式时为 null。放在这里的原因与 [artistIdentityKey] 相同 */
    fun canonicalSourceKey(): String? = sourceStableKey?.let(::canonicalSongKeyOrNull)

    /**
     * 歌手身份键：优先用网易云返回的完整歌手列表（同名歌曲可能有多个艺人），
     * 回退到展示用的歌手名。放在这里是因为播放策略层的依赖边界不允许引用
     * 平台明细类型。
     */
    fun artistIdentityKey(): String {
        val fromSummary = neteaseArtists
            ?.map { it.name.trim() }
            ?.filter { it.isNotEmpty() }
            ?.sorted()
            ?.joinToString("/")
            ?.lowercase()
            .orEmpty()
        return if (fromSummary.isNotEmpty()) fromSummary else artist.trim().lowercase()
    }

    fun dislikeArtistKeys(): Set<String> = buildSet {
        val artists = neteaseArtists.orEmpty()
        if (artists.isEmpty()) {
            artist.split('/').filter { it.isNotBlank() }.forEach { add(dislikeArtistKey(0L, it)) }
        } else {
            artists.forEach { summary ->
                if (summary.id > 0L) add(dislikeArtistKey(summary.id, summary.name))
                if (summary.name.isNotBlank()) add(dislikeArtistKey(0L, summary.name))
            }
        }
        add(artistIdentityKey())
    }

    /**
     * 只剩歌手名、没有编号的网易云歌曲，每位歌手的名字键，用来和按编号记的条目对。别的歌没有。
     *
     * 网易云的几位歌手之间是带空格的斜杠。AC/DC 这样的名字自己也有斜杠，不能再拆，不然会对上名叫 DC 的另一位
     */
    fun unnumberedArtistKeys(): Set<String> {
        if (!neteaseArtists.isNullOrEmpty() || !isNeteaseSource()) return emptySet()
        return artist.split(" / ").filter { it.isNotBlank() }.mapTo(LinkedHashSet()) { dislikeArtistKey(0L, it) }
    }

    /**
     * 是否确认是网易云音源。
     *
     * 与 [playbackSourceKey] 同口径的「肯定式」判断：本地文件、服务器歌曲、B 站、
     * YouTube 一律为 false。那些服务没有网易云的歌曲 id，拿它们去请求网易云接口
     * 只会返回别人的歌。
     */
    fun isNeteaseSource(): Boolean = playbackSourceKey() == ListenTogetherChannels.NETEASE
}

/** 按网易云歌手编号记的键都这样开头 */
const val DISLIKE_ARTIST_ID_PREFIX = "netease-artist:"

fun dislikeArtistKey(id: Long, name: String): String =
    if (id > 0L) "$DISLIKE_ARTIST_ID_PREFIX$id" else "artist:${name.trim().lowercase()}"
