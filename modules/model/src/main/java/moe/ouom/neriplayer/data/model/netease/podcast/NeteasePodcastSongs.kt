package moe.ouom.neriplayer.data.model.netease.podcast

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

/**
 * 播客单集在 [SongItem.albumId] 里留的标记。
 * 网易云的专辑编号都是正数，本地专辑编号也不会是负数，所以不会和普通歌曲撞上；
 * 没有电台名称的短单集也靠它认出自己，并且能跟着历史和队列一起持久化。
 */
const val NETEASE_PODCAST_ALBUM_ID = -1L

/** 是否是播客单集。续播规则和播放页标识都靠它 */
fun SongItem.isPodcastEpisode(): Boolean =
    hasNeteasePodcastMarker() || neteasePodcastNameOrNull() != null

private fun SongItem.hasNeteasePodcastMarker(): Boolean {
    if (albumId != NETEASE_PODCAST_ALBUM_ID) return false
    val tagged = album.startsWith(SongSourceTags.NETEASE)
    return if (channelId.isNullOrBlank()) tagged else channelId == ListenTogetherChannels.NETEASE
}

/**
 * 这首歌是播客单集时返回播客的名字。
 *
 * 单集和网易云的歌走同一条路，新单集会在专辑编号里留 [NETEASE_PODCAST_ALBUM_ID] 标记。
 * 旧记录和下载回来的文件没有这个标记，只能从样子认：没有专辑，专辑名和作者都是播客的名字。
 * 从播放统计里点开的歌没有 [SongItem.channelId]，这时看专辑名的来源标记。
 * 曲库里的歌带着歌手的编号，单集没有，歌手的同名专辑靠这个分开
 */
fun SongItem.neteasePodcastNameOrNull(): String? {
    val tagged = album.startsWith(SongSourceTags.NETEASE)
    val fromNetease = if (channelId.isNullOrBlank()) tagged else channelId == ListenTogetherChannels.NETEASE
    if (!fromNetease || !neteaseArtists.isNullOrEmpty()) return null
    if (albumId != 0L && albumId != NETEASE_PODCAST_ALBUM_ID) return null
    // 先比完整的，播客自己的名字也可能以来源标记开头
    val podcast = (originalArtist ?: artist).ifBlank { return null }
    return podcast.takeIf { album == it || album.removePrefix(SongSourceTags.NETEASE) == it }
}
