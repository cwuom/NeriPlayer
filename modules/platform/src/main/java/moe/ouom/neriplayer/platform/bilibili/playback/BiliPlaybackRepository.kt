package moe.ouom.neriplayer.platform.bilibili.playback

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
 *
 * File: moe.ouom.neriplayer.core.api.bili/BiliPlaybackRepository
 * Created: 2025/8/14
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.platform.bilibili.playback.quality.selectStreamByPreference

interface BiliAudioDataSource {
    val client: BiliClient

    /**
     * 获取当前视频的所有可用音频流
     */
    suspend fun fetchAudioStreams(bvid: String, cid: Long): List<BiliAudioStreamInfo>
}

/**
 * 播放仓库: 按设置的默认音质选择音轨, 失败则逐级降级直到有可用
 */
class BiliPlaybackRepository(
    private val source: BiliAudioDataSource,
    private val preferredQuality: suspend () -> String
) {
    suspend fun getBestPlayableAudio(
        bvid: String,
        cid: Long,
        preferredKeyOverride: String? = null
    ): BiliAudioStreamInfo? {
        val prefKey = preferredKeyOverride ?: preferredQuality()
        val streams = source.fetchAudioStreams(bvid, cid)
        return selectStreamByPreference(streams, prefKey).also { logSelection(bvid, cid, prefKey, streams, it) }
    }

    suspend fun getAudioWithDecision(
        bvid: String,
        cid: Long,
        preferredKeyOverride: String? = null
    ): Pair<List<BiliAudioStreamInfo>, BiliAudioStreamInfo?> {
        val prefKey = preferredKeyOverride ?: preferredQuality()
        val streams = source.fetchAudioStreams(bvid, cid)
        val chosen = selectStreamByPreference(streams, prefKey)
        logSelection(bvid, cid, prefKey, streams, chosen)
        return streams to chosen
    }

    private fun logSelection(
        bvid: String,
        cid: Long,
        preferred: String,
        available: List<BiliAudioStreamInfo>,
        chosen: BiliAudioStreamInfo?
    ) {
        val candidates = available.joinToString { "${it.qualityTag ?: "normal"}/${it.bitrateKbps}k" }
        val picked = chosen?.let { "id=${it.id} ${it.qualityTag ?: "normal"}/${it.bitrateKbps}k ${it.mimeType}" } ?: "none"
        NPLogger.i("NERI-BiliPlayback", "音轨选择: bvid=$bvid, cid=$cid, preferred=$preferred, chosen=$picked, available=[$candidates]")
    }
}
