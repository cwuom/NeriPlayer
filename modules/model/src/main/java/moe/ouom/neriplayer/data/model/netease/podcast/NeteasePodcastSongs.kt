package moe.ouom.neriplayer.data.model.netease.podcast

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

/** 是不是播客的一期。记住听到哪的规则对它放得更宽 */
fun SongItem.isPodcastEpisode(): Boolean = neteasePodcastNameOrNull() != null

/**
 * 这首歌是播客单集时返回播客的名字。
 *
 * 单集和网易云的歌走同一条路，存进歌单、历史和下载以后也没有专门的标记，只能从样子认。
 * 专辑编号会随同步传给旧版本、桌面版和 iPhone，不能往里面写特殊的值当标记。
 * 认的是这几点：没有专辑，专辑名和作者都是播客的名字。从播放统计里点开的歌没有 [SongItem.channelId]，这时看专辑名的来源标记。
 * 曲库里的歌带着歌手的编号，单集没有，歌手的同名专辑靠这个分开
 */
fun SongItem.neteasePodcastNameOrNull(): String? {
    val tagged = album.startsWith(SongSourceTags.NETEASE)
    val fromNetease = if (channelId.isNullOrBlank()) tagged else channelId == ListenTogetherChannels.NETEASE
    if (!fromNetease || albumId != 0L || !neteaseArtists.isNullOrEmpty()) return null
    // 先比完整的，播客自己的名字也可能以来源标记开头
    val podcast = (originalArtist ?: artist).ifBlank { return null }
    return podcast.takeIf { album == it || album.removePrefix(SongSourceTags.NETEASE) == it }
}
