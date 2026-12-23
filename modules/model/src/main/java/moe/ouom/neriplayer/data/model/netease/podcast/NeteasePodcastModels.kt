package moe.ouom.neriplayer.data.model.netease.podcast

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

/** 网易云播客分类。 */
@Parcelize
data class NeteasePodcastCategory(
    val id: Long,
    val name: String,
    val coverUrl: String? = null
) : Parcelable

/** 网易云播客电台（djradio）摘要。 */
@Parcelize
data class NeteasePodcastRadio(
    val id: Long,
    val name: String,
    val coverUrl: String? = null,
    val creatorName: String = "",
    val description: String? = null,
    val category: String? = null,
    val programCount: Int = 0,
    val subCount: Long = 0L,
    val playCount: Long = 0L,
    val rcmdText: String? = null
) : Parcelable

/**
 * 网易云播客单集。
 *
 * [songId] 是节目 mainSong 的歌曲 ID，播放时直接复用网易云现有的播放地址解析链路，
 * 因此播客单集可以无损进入统一队列、歌词、下载、统计和一起听。
 */
@Parcelize
data class NeteasePodcastProgram(
    val id: Long,
    val songId: Long,
    val name: String,
    val radioName: String,
    val coverUrl: String? = null,
    val description: String? = null,
    val durationMs: Long = 0L,
    val publishTimeMs: Long = 0L,
    val listenerCount: Long = 0L,
    val commentCount: Long = 0L,
    val albumId: Long = 0L,
    val radioId: Long = 0L
) : Parcelable {
    /** 映射为统一播放模型，保持网易云来源身份。 */
    fun toSongItem(): SongItem = SongItem(
        id = songId,
        name = name,
        artist = radioName.ifBlank { "网易云播客" },
        album = SongSourceTags.NETEASE + radioName.ifBlank { "播客" },
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = coverUrl,
        channelId = ListenTogetherChannels.NETEASE,
        audioId = songId.toString(),
        neteaseArtists = emptyList()
    )
}

/** 播客分页结果。 */
data class NeteasePodcastPage<T>(
    val items: List<T> = emptyList(),
    val hasMore: Boolean = false
)
