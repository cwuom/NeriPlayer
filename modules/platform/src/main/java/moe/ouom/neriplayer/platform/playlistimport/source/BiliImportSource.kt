package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry

private const val BILI_FAVORITE_TYPE_VIDEO = 2
private const val BILI_INVALID_VIDEO_TITLE = "已失效视频"

internal class BiliImportSource(private val client: BiliClient) {
    suspend fun favorite(mediaId: Long): RemoteImportPlaylist? {
        // 只用来起名字，拿不到也照样导入
        val folder = runCatchingNonCancellation { client.getFavFolderInfo(mediaId) }.getOrNull()
        val firstPage = client.getFavFolderContents(mediaId)
        val entries = client.getAllFavFolderItemsResult(mediaId, firstPage).items.mapNotNull { it.toImportEntry() }
        return RemoteImportPlaylist(
            name = folder?.title.orEmpty(),
            entries = entries,
            declaredCount = maxOf(folder?.count ?: 0, firstPage.info.count, entries.size)
        )
    }
}

/** 收藏夹里的视频本身就是可播放的音源，直接导入；失效稿件和非视频条目跳过 */
internal fun FavResourceItem.toImportEntry(): PlaylistImportEntry? {
    val videoId = bvid?.trim().orEmpty()
    if (type != BILI_FAVORITE_TYPE_VIDEO || videoId.isEmpty() || durationSec <= 0) return null
    if (title == BILI_INVALID_VIDEO_TITLE) return null
    val song = SongItem(
        id = id,
        name = title,
        artist = upperName,
        album = buildBiliSongAlbum(bvid = videoId),
        albumId = 0L,
        durationMs = durationSec * 1_000L,
        coverUrl = coverUrl,
        channelId = "bilibili",
        audioId = id.toString()
    )
    return PlaylistImportEntry(
        title = title,
        artist = upperName,
        durationMs = song.durationMs,
        biliBvid = videoId,
        resolvedSong = song,
        raw = title
    )
}
