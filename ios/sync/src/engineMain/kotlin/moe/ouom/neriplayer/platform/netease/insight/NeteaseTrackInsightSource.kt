package moe.ouom.neriplayer.platform.netease.insight

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

/** 安卓那边还负责取情绪和高潮，这里只留按歌词认歌要用的一条 */
internal object NeteaseTrackInsightSource {
    /** 这首歌在网易云的编号 */
    fun subjectOf(song: SongItem): Long? =
        song.audioId?.takeIf { song.channelId == ListenTogetherChannels.NETEASE }?.toLongOrNull()?.takeIf { it > 0L }
}
