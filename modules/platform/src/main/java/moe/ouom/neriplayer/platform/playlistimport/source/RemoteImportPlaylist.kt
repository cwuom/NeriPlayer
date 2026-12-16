package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry

/** 分享链接展开后的歌单 */
data class RemoteImportPlaylist(
    val name: String,
    val entries: List<PlaylistImportEntry>,
    /** 平台声明的歌曲总数，比 [entries] 多说明有一部分没取到 */
    val declaredCount: Int = entries.size
) {
    val missingCount: Int get() = (declaredCount - entries.size).coerceAtLeast(0)
}

/** 链接打不开、歌单是私密的，或平台返回了看不懂的内容 */
class PlaylistImportLinkException(message: String, cause: Throwable? = null) : IOException(message, cause)
