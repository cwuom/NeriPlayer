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

/** 播客分类，浏览热门时按 [id] 筛选 */
data class NeteasePodcastCategory(val id: Long, val name: String)

/** 一档播客，网易云接口里叫电台（djradio） */
@Parcelize
data class NeteasePodcastRadio(
    val id: Long,
    val name: String,
    val coverUrl: String? = null,
    val creatorName: String = "",
    val description: String = "",
    val category: String = "",
    val programCount: Int = 0,
    val subCount: Long = 0L,
    /** 只有详情接口会给，其他列表里总是 false */
    val subscribed: Boolean = false
) : Parcelable

/** 播客的一期。[songId] 是音频对应的歌曲，播放地址、下载和播放队列都按这首歌处理 */
data class NeteasePodcastProgram(
    val id: Long,
    val songId: Long,
    val name: String,
    val radioName: String,
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val publishTimeMs: Long = 0L,
    val listenerCount: Long = 0L
)

/**
 * 一页结果。接口给的条数经常比要的少几条，下一页要按请求的条数往后翻，
 * 用 [items] 的条数推进会重复取到同一批
 */
data class NeteasePodcastPage<T>(val items: List<T> = emptyList(), val hasMore: Boolean = false)
