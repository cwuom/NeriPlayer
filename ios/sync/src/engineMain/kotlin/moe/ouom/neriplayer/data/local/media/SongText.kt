package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.sync.policy.isLocalMediaUri

fun SongItem.displayName(): String = customName ?: name

fun SongItem.displayArtist(): String = customArtist ?: artist

fun SongItem.displayCoverUrl(): String? = customCoverUrl ?: coverUrl

fun SongItem.isLocalSong(): Boolean =
    channelId == ListenTogetherChannels.LOCAL || !localFilePath.isNullOrBlank() || isLocalMediaUri(mediaUri)

/** 文件里没写歌手时各种播放器留下的占位文字，不能当成真名去匹配 */
internal val LOCAL_METADATA_PLACEHOLDERS = setOf(
    "<unknown>", "<unknown artist>", "<unknown album>", "unknown", "unknown artist", "unknown album", "未知", "未知歌手", "未知艺术家", "未知专辑"
)

/** 安卓那边还管着系统媒体库，这里只留命名要用的一条 */
internal object LocalSongSupport {
    fun isPlaceholderAlbum(album: String?): Boolean {
        val name = album?.trim()
        return name.isNullOrEmpty() || name == "__local_files__" || name in LOCAL_NAMES
    }

    private val LOCAL_NAMES = setOf("本地文件", "Local Files")
}

/** 有的工具和早期的收藏导入会把来源写在专辑名前面，归专辑时去掉，不然同一张会拆成几张。规则与安卓的 LocalSongAlbumDisplay 相同 */
fun SongItem.libraryAlbumTitle(): String {
    val name = album.trim()
    val isNetease = name.startsWith(NETEASE_LABEL, ignoreCase = true)
    // 普通本地文件的专辑名恰好这样开头时要保留
    if (isNetease && !isNeteaseImport()) return name
    val label = SOURCE_LABEL.find(name)
    val title = when {
        label != null -> name.substring(label.range.last + 1)
        isNetease && name.getOrNull(NETEASE_LABEL.length)?.isWhitespace() != true -> name.substring(NETEASE_LABEL.length).trim()
        else -> name
    }
    return title.takeUnless(LocalSongSupport::isPlaceholderAlbum).orEmpty()
}

private const val NETEASE_LABEL = SongSourceTags.NETEASE
private val SOURCE_LABEL = Regex("""^(?:$NETEASE_LABEL|(?:网易云|QQ)(?:音乐)?)\s*[-:：_|]+\s*""", RegexOption.IGNORE_CASE)

private fun SongItem.isNeteaseImport(): Boolean {
    val source = sourceStableKey.orEmpty().trim().split('|', limit = 3)
    return channelId.equals(NETEASE_LABEL, ignoreCase = true) ||
        source.size == 3 && source[0].toLongOrNull() != null && source[1].equals(NETEASE_LABEL, ignoreCase = true) && source[2].isBlank()
}
