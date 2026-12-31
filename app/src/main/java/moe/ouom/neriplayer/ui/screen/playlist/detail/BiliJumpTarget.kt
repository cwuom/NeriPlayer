package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliCidOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliVideoNumberOrNull

/**
 * 打开 B 站的一个列表后定位到哪个视频，[loaded] 是已经加载的 [videos] 里上次放的那个。
 *
 * 合集一次只取十几个，后面的要滑到底才接着取。[hasMore] 时最近放的可能还在后面，这时是 null，不跳到更早放过的那个
 */
@Composable
internal fun rememberBiliJumpTarget(videos: List<SongItem>, uploader: String?, loaded: LastPlayedSong?, hasMore: Boolean): LastPlayedSong? {
    if (!hasMore) return loaded
    val toCome = remember(uploader) { { song: SongItem -> song.mayBeFrom(uploader) } }
    return rememberLastPlayedSong(videos, rowKey = SongItem::biliVideoNumberOrNull, toCome = toCome)
}

/**
 * 历史里不写视频在哪个合集，但是一个合集里都是同一位 UP 主的，别人的视频就肯定不在里面。
 * 分 P 的作者可能是从标题里取的，看不出是谁的视频，也当作可能在
 */
internal fun SongItem.mayBeFrom(uploader: String?): Boolean =
    biliVideoNumberOrNull() != null && (biliCidOrNull() != null || (originalArtist ?: artist) == uploader)
