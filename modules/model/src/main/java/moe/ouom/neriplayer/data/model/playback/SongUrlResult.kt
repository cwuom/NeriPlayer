package moe.ouom.neriplayer.data.model.playback

import moe.ouom.neriplayer.data.model.extension.ModAction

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
 * File: moe.ouom.neriplayer.core.player.model/SongUrlResult
 * Updated: 2026/3/23
 */

data class PlaybackUrlCandidate(
    val url: String,
    val candidateUrls: List<String> = emptyList(),
    val mimeType: String? = null,
    val expectedContentLength: Long? = null,
    val audioInfo: PlaybackAudioInfo? = null,
    val representationIdentity: String? = null,
    val cacheKeyOverride: String? = null,
    val isPreviewClip: Boolean = false,
    val deferredNeteaseAutoBiliCandidateId: String? = null
) {
    fun playbackUrls(): List<String> = buildList {
        add(url)
        addAll(candidateUrls)
    }.map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
}

sealed class SongUrlResult {
    data class Success(
        val url: String,
        val candidateUrls: List<String> = emptyList(),
        val durationMs: Long? = null,
        val mimeType: String? = null,
        val noticeMessage: String? = null,
        val expectedContentLength: Long? = null,
        val audioInfo: PlaybackAudioInfo? = null,
        val representationIdentity: String? = null,
        val cacheKeyOverride: String? = null,
        val isNeteaseLocalFallback: Boolean = false,
        val isPreviewClip: Boolean = false,
        val fallbackCandidates: List<PlaybackUrlCandidate> = emptyList(),
        val deferredNeteaseAutoBiliCandidateId: String? = null,
        /** 和 [noticeMessage] 一起出现的按钮 */
        val noticeAction: ModAction? = null,
        /** 来源说了地址能用多久时才有，是开机以来的时间 */
        val expiresAtMs: Long? = null,
        /** 地址里只列出分片的那些，声音不在这个文件里 */
        val playlistUrls: Set<String> = emptySet()
    ) : SongUrlResult() {
        /** 只留下整个文件的地址，一个也没有时返回 null */
        fun withoutPlaylists(): Success? {
            if (playlistUrls.isEmpty()) return this
            val files = playbackUrls().filterNot(playlistUrls::contains)
            return copy(url = files.firstOrNull() ?: return null, candidateUrls = files.drop(1), playlistUrls = emptySet())
        }

        fun playbackUrls(): List<String> = buildList {
            add(url)
            addAll(candidateUrls)
        }.map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        fun playbackCandidates(): List<PlaybackUrlCandidate> {
            val primary = playbackUrls().map { playbackUrl ->
                PlaybackUrlCandidate(
                    url = playbackUrl,
                    mimeType = mimeType,
                    expectedContentLength = expectedContentLength,
                    audioInfo = audioInfo,
                    representationIdentity = representationIdentity,
                    cacheKeyOverride = cacheKeyOverride,
                    isPreviewClip = isPreviewClip,
                    deferredNeteaseAutoBiliCandidateId = deferredNeteaseAutoBiliCandidateId
                )
            }
            return (primary + fallbackCandidates.flatMap { candidate ->
                candidate.playbackUrls().map { playbackUrl -> candidate.copy(url = playbackUrl) }
            }).distinctBy { it.url }
        }
    }

    object WaitingForAuthoritativeStream : SongUrlResult()
    object RequiresLogin : SongUrlResult()
    object Failure : SongUrlResult()
}
