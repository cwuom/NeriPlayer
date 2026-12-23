package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.model.SongItem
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

/** 安卓还要清理早期收藏导入时拼在专辑名前的来源，iOS 没有那样的数据 */
fun SongItem.libraryAlbumTitle(): String = album.trim().takeUnless(LocalSongSupport::isPlaceholderAlbum).orEmpty()
