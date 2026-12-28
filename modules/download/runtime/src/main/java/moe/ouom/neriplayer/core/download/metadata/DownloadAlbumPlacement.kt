package moe.ouom.neriplayer.core.download.metadata

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseAlbumPlacements

private const val TAG = "DownloadAlbumPlacement"

/** 音频已经下好了，不能为了几个标签一直等 */
private val LOOKUP_TIMEOUT = 5.seconds

/** 在线歌曲和已经下载好的本地文件都算；其他平台的歌返回 null */
internal fun SongItem.neteaseSourceIdOrNull(): Long? = remoteNeteaseSongIdOrNull() ?: neteaseSongIdOfLocalCopyOrNull()

/**
 * 查 [song] 在网易云专辑里的位置，写标签时要用
 *
 * [SongItem] 不带曲目号和专辑艺术家。查不到、超时或来自其他平台时返回 null，标签照写，下载不算失败
 */
internal suspend fun findAlbumPlacement(
    song: SongItem,
    loadDetail: suspend (List<Long>) -> String = { DownloadHosts.sources.neteaseClient.getSongDetailByIdsCancellable(it) }
): NeteaseAlbumPlacement? {
    val songId = song.neteaseSourceIdOrNull() ?: return null
    return try {
        withTimeoutOrNull(LOOKUP_TIMEOUT) { parseNeteaseAlbumPlacements(loadDetail(listOf(songId)))[songId] }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "专辑曲目号没有查到，按单曲信息写标签: songId=$songId, error=${error.message}")
        null
    }
}
