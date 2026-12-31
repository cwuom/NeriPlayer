package moe.ouom.neriplayer.platform.bilibili.playback.resolver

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
 * File: moe.ouom.neriplayer.core.api.bili/BiliSongResolver
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.playback.ResolvedBiliSong
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliVideoIdCodec
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags

private const val TAG = "NERI-BiliSongResolver"
private val biliPartPrefixRegex = Regex("^\\d+\\.\\s*")
private val biliPartSeparatorRegex = Regex("\\s[-\\u2013\\u2014]\\s")
private val biliBvidRegex = Regex("BV[0-9A-Za-z]{10}")

fun buildBiliSongAlbum(
    cid: Long? = null,
    bvid: String? = null
): String {
    val normalizedCid = cid?.takeIf { it > 0L }
    val normalizedBvid = bvid?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedCid == null && normalizedBvid == null) {
        return SongSourceTags.BILIBILI
    }
    return buildString {
        append(SongSourceTags.BILIBILI)
        append('|')
        normalizedCid?.let(::append)
        normalizedBvid?.let {
            append('|')
            append(it)
        }
    }
}

fun buildBiliPartSong(
    page: VideoPage,
    basicInfo: VideoBasicInfo,
    coverUrl: String
): SongItem {
    val (title, artist) = parseBiliPartMetadata(page.part, basicInfo.ownerName)
    return SongItem(
        id = basicInfo.aid,
        name = title,
        artist = artist,
        album = buildBiliSongAlbum(
            cid = page.cid,
            bvid = basicInfo.bvid
        ),
        albumId = 0L,
        durationMs = page.durationSec * 1000L,
        coverUrl = coverUrl,
        channelId = "bilibili",
        audioId = basicInfo.aid.toString(),
        subAudioId = page.cid.toString()
    )
}

private fun parseBiliPartMetadata(part: String, fallbackArtist: String): Pair<String, String> {
    val rawTitle = part.trim()
    val normalizedTitle = rawTitle.replace(biliPartPrefixRegex, "").trim().ifBlank { rawTitle }
    val separators = biliPartSeparatorRegex.findAll(normalizedTitle).toList()
    val separatorMatch = separators.singleOrNull() ?: return normalizedTitle to fallbackArtist

    val title = normalizedTitle.substring(0, separatorMatch.range.first).trim()
    val artist = normalizedTitle.substring(separatorMatch.range.last + 1).trim()
    return if (title.isBlank() || artist.isBlank()) {
        normalizedTitle to fallbackArtist
    } else {
        title to artist
    }
}

suspend fun resolveBiliSong(song: SongItem, client: BiliClient): ResolvedBiliSong? {
    val sourceBvid = song.biliBvidFromAudioIdOrNull()
    if (sourceBvid != null) {
        // 桌面同步的 id 是收藏记录的稳定键, 不能作为 avid 或旧版分 P 编码查询
        return resolveByBvid(song, client, sourceBvid, preferredCid = song.biliCidOrNull())
    }

    val resolutionSong = song.toBiliResolutionSongOrNull() ?: return null

    val storedCid = resolutionSong.biliCidOrNull()
    val storedBvid = resolutionSong.biliBvidOrNull()

    if (storedBvid != null) {
        val resolved = resolveByBvid(
            song = resolutionSong,
            client = client,
            bvid = storedBvid,
            preferredCid = storedCid
        )
        if (resolved != null) return resolved
    }

    if (storedCid != null) {
        // 已指定分 P 时不能退回首页或同名分 P，否则会下载另一段音频
        return resolveByCandidates(
            song = resolutionSong,
            client = client,
            preferredCid = storedCid
        )
    }

    val direct = resolveDirect(resolutionSong, client)
    if (direct != null && resolutionSong.audioId?.trim()?.toLongOrNull() == resolutionSong.id) return direct
    val legacy = resolveLegacy(resolutionSong, client)

    return legacy ?: direct
}

data class BiliStoredPlaybackIds(val bvid: String, val cid: Long)

/** [resolveBiliSong] 最先按这组 bvid 和 cid 请求 view；两者都已保存时调用方可以同时请求 playurl */
fun SongItem.biliStoredPlaybackIdsOrNull(): BiliStoredPlaybackIds? {
    val idSource = if (biliBvidFromAudioIdOrNull() != null) this else toBiliResolutionSongOrNull() ?: return null
    val bvid = idSource.biliBvidOrNull() ?: return null
    val cid = idSource.biliCidOrNull() ?: return null
    return BiliStoredPlaybackIds(bvid = bvid, cid = cid)
}

/** 没写明分 P 的歌曲，[resolveBiliSong] 选视频和分 P 时用到的全部信息；这些都相同才会选中同一段音频 */
data class BiliPartLookup(val avid: Long, val avidIsSource: Boolean, val bvid: String?, val name: String)

/** 歌曲自己写明了分 P 时为空，它选中的分 P 不能代表同一视频的其他歌曲 */
fun SongItem.biliPartLookupOrNull(): BiliPartLookup? {
    if (biliCidOrNull() != null) return null
    val avid = biliAvidOrNull() ?: return null
    return BiliPartLookup(
        avid = avid,
        // 只有 id 时可能是旧版的分 P 编码，同一个数字会解析到另一个视频
        avidIsSource = audioId?.trim()?.toLongOrNull() == avid,
        bvid = biliBvidOrNull(),
        name = name
    )
}

internal fun SongItem.toBiliResolutionSongOrNull(): SongItem? {
    val biliAlbum = album.startsWith(SongSourceTags.BILIBILI, ignoreCase = true)
    if (!biliAlbum && !channelId.equals("bilibili", ignoreCase = true)) return null
    // 本地歌曲的 id 可能是稳定键摘要，明确保存的来源 avid 优先
    val avid = audioId?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        ?: id.takeIf { biliAlbum && it > 0L }
        ?: return null
    val cid = biliCidOrNull()
    val bvid = biliBvidOrNull()
    return copy(
        id = avid,
        album = buildBiliSongAlbum(cid = cid, bvid = bvid)
    )
}

fun SongItem.biliAvidOrNull(): Long? {
    val isBiliSong = channelId.equals("bilibili", ignoreCase = true) ||
        album.startsWith(SongSourceTags.BILIBILI, ignoreCase = true)
    if (!isBiliSong) return null

    biliBvidFromAudioIdOrNull()?.let { bvid ->
        return BiliVideoIdCodec.bvidToAid(bvid).takeIf { it > 0L }
    }
    return audioId
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: id.takeIf { it > 0L }
}

/**
 * 用来比较两首歌是不是同一个视频的编号
 *
 * 桌面版只存 BV 号，旧版的数字里混着分 P 序号，所以有 BV 号时以它换算出来的为准
 */
fun SongItem.biliVideoNumberOrNull(): Long? =
    biliBvidOrNull()?.let(BiliVideoIdCodec::bvidToAid)?.takeIf { it > 0L } ?: biliAvidOrNull()

fun SongItem.biliCidOrNull(): Long? {
    val isBiliSong = channelId.equals("bilibili", ignoreCase = true) ||
        album.startsWith(SongSourceTags.BILIBILI, ignoreCase = true)
    if (!isBiliSong) return null

    return subAudioId
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: album
            .substringAfter('|', "")
            .substringBefore('|')
            .trim()
            .toLongOrNull()
            ?.takeIf { it > 0L }
}

fun SongItem.biliBvidOrNull(): String? {
    val isBiliSong = channelId.equals("bilibili", ignoreCase = true) ||
        album.startsWith(SongSourceTags.BILIBILI, ignoreCase = true)
    if (!isBiliSong) return null

    return biliBvidFromAudioIdOrNull()
        ?: album.split('|').getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
}

fun SongItem.biliBvidFromAudioIdOrNull(): String? {
    if (!channelId.equals("bilibili", ignoreCase = true)) return null
    return audioId?.trim()?.takeIf(biliBvidRegex::matches)
}

internal fun selectBiliPlaybackPage(
    pages: List<VideoPage>,
    songName: String,
    preferredCid: Long? = null
): VideoPage? {
    if (preferredCid != null) {
        return pages.firstOrNull { page -> page.cid == preferredCid }
    }
    return pages.firstOrNull { page -> page.part == songName }
        ?: pages.firstOrNull()
}

private suspend fun resolveByBvid(
    song: SongItem,
    client: BiliClient,
    bvid: String,
    preferredCid: Long?
): ResolvedBiliSong? {
    val videoInfo = fetchBiliVideoOrNull { client.getVideoBasicInfoByBvid(bvid) } ?: return null
    val pageInfo = selectBiliPlaybackPage(
        pages = videoInfo.pages,
        songName = song.name,
        preferredCid = preferredCid
    )
    if (preferredCid != null && pageInfo == null) {
        NPLogger.w(TAG, "视频里没有指定的分 P: bvid=$bvid, cid=$preferredCid, pages=${videoInfo.pages.size}")
        return null
    }
    return ResolvedBiliSong(
        avid = videoInfo.aid,
        cid = pageInfo?.cid ?: 0L,
        videoInfo = videoInfo,
        pageInfo = pageInfo
    )
}

private suspend fun resolveByCandidates(
    song: SongItem,
    client: BiliClient,
    preferredCid: Long
): ResolvedBiliSong? {
    val direct = fetchBiliVideoOrNull { client.getVideoBasicInfoByAvid(song.id) }
    val directPage = direct?.pages?.firstOrNull { it.cid == preferredCid }
    if (direct != null && directPage != null) {
        return ResolvedBiliSong(
            avid = song.id,
            cid = directPage.cid,
            videoInfo = direct,
            pageInfo = directPage
        )
    }

    val legacyAvid = song.id / 10_000L
    if (legacyAvid <= 0L) return null

    val legacy = fetchBiliVideoOrNull { client.getVideoBasicInfoByAvid(legacyAvid) }
    val legacyPage = legacy?.pages?.firstOrNull { it.cid == preferredCid }
    if (legacy != null && legacyPage != null) {
        return ResolvedBiliSong(
            avid = legacyAvid,
            cid = legacyPage.cid,
            videoInfo = legacy,
            pageInfo = legacyPage
        )
    }

    NPLogger.w(TAG, "按 avid 找不到指定的分 P: avid=${song.id}, legacyAvid=$legacyAvid, cid=$preferredCid, directFound=${direct != null}, legacyFound=${legacy != null}")
    return null
}

private suspend fun resolveDirect(song: SongItem, client: BiliClient): ResolvedBiliSong? {
    val videoInfo = fetchBiliVideoOrNull { client.getVideoBasicInfoByAvid(song.id) } ?: return null
    val pageInfo = selectBiliPlaybackPage(
        pages = videoInfo.pages,
        songName = song.name
    )

    val looksDirect = pageInfo?.part == song.name || videoInfo.title == song.name ||
        videoInfo.pages.size == 1
    if (!looksDirect) {
        NPLogger.d(TAG, "avid 对应的视频与歌名对不上，改按旧版编码解析: avid=${song.id}, pages=${videoInfo.pages.size}")
        return null
    }

    val cid = pageInfo?.cid ?: 0L
    return ResolvedBiliSong(
        avid = song.id,
        cid = cid,
        videoInfo = videoInfo,
        pageInfo = pageInfo
    )
}

private suspend fun resolveLegacy(song: SongItem, client: BiliClient): ResolvedBiliSong? {
    val legacyAvid = song.id / 10_000L
    val legacyPage = (song.id % 10_000L).toInt()
    if (legacyAvid <= 0L || legacyPage <= 0) return null

    val videoInfo = fetchBiliVideoOrNull { client.getVideoBasicInfoByAvid(legacyAvid) } ?: return null
    val pageInfo = videoInfo.pages.firstOrNull { page ->
        page.page == legacyPage || page.part == song.name
    } ?: return null

    return ResolvedBiliSong(
        avid = legacyAvid,
        cid = pageInfo.cid,
        videoInfo = videoInfo,
        pageInfo = pageInfo
    )
}

private suspend fun fetchBiliVideoOrNull(
    fetch: suspend () -> VideoBasicInfo
): VideoBasicInfo? = try {
    fetch()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    NPLogger.w(TAG, "读取视频信息失败", error)
    LyricLoadFailure.note(instead = null)
}
