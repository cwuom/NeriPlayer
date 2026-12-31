package moe.ouom.neriplayer.ui.viewmodel.playlist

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
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/NeteaseCollectionDetailViewModel
 * Created: 2025/8/10
 */

import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseArtistSummaries
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongSubtitle
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseRadarPlaylistDefinitions
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.isNeteaseRadarPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.toPlaylistSummary
import org.json.JSONArray
import org.json.JSONObject

internal const val NETEASE_PLAYLIST_SIGNATURE_TRACK_LIMIT = 100

internal fun resolveNeteaseCollectionCoverUrl(
    primary: String?,
    fallback: String? = null
): String {
    return normalizeNeteaseCollectionCoverUrl(primary)
        ?: normalizeNeteaseCollectionCoverUrl(fallback)
        ?: ""
}

private fun normalizeNeteaseCollectionCoverUrl(url: String?): String? {
    val normalized = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return normalized.replaceFirst(Regex("^http://"), "https://")
}

private fun positiveOr(value: Long, fallback: Long): Long = if (value > 0L) value else fallback

private fun positiveOr(value: Int, fallback: Int): Int = if (value > 0) value else fallback

internal fun refreshNeteasePlaylistCachedHeader(
    cached: CachedNeteasePlaylistDetail,
    fresh: NeteaseCollectionHeader?
): CachedNeteasePlaylistDetail {
    fresh ?: return cached
    val previous = cached.header
    return cached.copy(
        header = CachedNeteasePlaylistHeader(
            id = previous.id,
            name = fresh.name.ifBlank { previous.name },
            coverUrl = fresh.coverUrl.ifBlank { previous.coverUrl },
            playCount = positiveOr(fresh.playCount, previous.playCount),
            trackCount = positiveOr(fresh.trackCount, previous.trackCount)
        )
    )
}

internal fun shouldReuseNeteasePlaylistCache(
    cached: CachedNeteasePlaylistDetail,
    expectedTrackCount: Int,
    recentTrackSignature: String,
    requireHeaderTrackCountMatch: Boolean
): Boolean {
    if (requireHeaderTrackCountMatch) {
        val cachedTrackCount = cached.header.trackCount.takeIf { it > 0 }
            ?: cached.tracks.size
        if (expectedTrackCount > 0 && cachedTrackCount != expectedTrackCount) return false
    }
    if (expectedTrackCount > 0 && cached.tracks.size < expectedTrackCount) return false
    return cached.recentTrackSignature == recentTrackSignature
}

internal fun isNeteasePlaylistCacheCompatible(
    cached: CachedNeteasePlaylistDetail,
    requestedPlaylistId: Long,
    expectedRadarCacheContext: String
): Boolean {
    if (cached.playlistId != requestedPlaylistId) return false
    if (!isNeteaseRadarPlaylist(requestedPlaylistId)) return true
    return cached.radarCacheContext == expectedRadarCacheContext
}

internal fun shouldAcceptNeteasePlaylistLoadResult(
    requestedPlaylistId: Long,
    activePlaylistId: Long,
    requestRadarCacheContext: String,
    currentRadarCacheContext: String
): Boolean {
    if (requestedPlaylistId != activePlaylistId) return false
    if (!isNeteaseRadarPlaylist(requestedPlaylistId)) return true
    return requestRadarCacheContext == currentRadarCacheContext
}

internal fun shouldAcceptNeteaseCollectionLoadResult(
    requestedCollectionId: Long,
    activeCollectionId: Long,
    requestGeneration: Long,
    activeGeneration: Long
): Boolean {
    return requestedCollectionId == activeCollectionId &&
        requestGeneration == activeGeneration
}

internal fun shouldHandleInitialNeteaseRadarContextEmission(
    isFirstEmission: Boolean,
    initialRadarCacheContext: String,
    emittedRadarCacheContext: String
): Boolean = !isFirstEmission || initialRadarCacheContext != emittedRadarCacheContext

internal fun resetNeteaseRadarPlaylistSummaryForContextChange(
    playlist: PlaylistSummary
): PlaylistSummary {
    if (!isNeteaseRadarPlaylist(playlist.id)) return playlist
    return NeteaseRadarPlaylistDefinitions
        .firstOrNull { definition -> definition.id == playlist.id }
        ?.toPlaylistSummary()
        ?: playlist.copy(
            name = playlist.name,
            picUrl = "",
            playCount = 0L,
            trackCount = 0
        )
}

internal fun prepareNeteasePlaylistEntryForContext(
    playlist: PlaylistSummary,
    knownCacheContext: String?,
    currentCacheContext: String
): PlaylistSummary {
    if (
        !isNeteaseRadarPlaylist(playlist.id) ||
        knownCacheContext != null && knownCacheContext == currentCacheContext
    ) {
        return playlist
    }
    return resetNeteaseRadarPlaylistSummaryForContextChange(playlist)
}

internal fun applyNeteaseRadarPlaylistHeader(
    playlist: PlaylistSummary,
    detailHeader: NeteaseCollectionHeader
): NeteaseCollectionHeader {
    if (!isNeteaseRadarPlaylist(playlist.id)) {
        return detailHeader
    }
    return detailHeader.copy(
        name = playlist.name.ifBlank { detailHeader.name },
        coverUrl = resolveNeteaseCollectionCoverUrl(
            primary = playlist.picUrl,
            fallback = detailHeader.coverUrl
        ),
        playCount = playlist.playCount.takeIf { it > 0L } ?: detailHeader.playCount,
        trackCount = playlist.trackCount.takeIf { it > 0 } ?: detailHeader.trackCount
    )
}

internal fun CachedNeteasePlaylistHeader.toNeteaseCollectionHeader(
    fallback: PlaylistSummary
): NeteaseCollectionHeader {
    return NeteaseCollectionHeader(
        id = id,
        isAlbum = false,
        name = name.ifBlank { fallback.name },
        coverUrl = coverUrl.ifBlank {
            normalizeNeteaseCollectionCoverUrl(fallback.picUrl) ?: ""
        },
        playCount = positiveOr(playCount, fallback.playCount),
        trackCount = positiveOr(trackCount, fallback.trackCount)
    )
}

internal class NeteaseCollectionResponseErrors(
    val apiCode: (Int) -> String,
    val missingNode: (String) -> String
)

internal data class ParsedNeteaseCollectionDetail(
    val header: NeteaseCollectionHeader,
    val tracks: List<SongItem>,
    val trackIds: List<Long> = emptyList()
)

internal fun ParsedNeteaseCollectionDetail.expectedTrackCount(): Int {
    return positiveOr(header.trackCount, positiveOr(trackIds.size, tracks.size))
}

internal fun parseNeteasePlaylistDetailResponse(
    raw: String,
    errors: NeteaseCollectionResponseErrors
): ParsedNeteaseCollectionDetail {
    val root = requireNeteaseOkRoot(raw, errors)
    val pl = root.optJSONObject("playlist") ?: error(errors.missingNode("playlist"))
    val header = NeteaseCollectionHeader(
        id = pl.optLong("id"),
        name = pl.optString("name"),
        coverUrl = pl.optString("coverImgUrl", "").replaceFirst(Regex("^http://"), "https://"),
        playCount = pl.optLong("playCount", 0L),
        trackCount = pl.optInt("trackCount", 0),
        isAlbum = false
    )
    return ParsedNeteaseCollectionDetail(
        header = header,
        tracks = parseNeteaseCollectionTracks(pl.optJSONArray("tracks")),
        trackIds = parseNeteaseTrackIds(pl.optJSONArray("trackIds"))
    )
}

internal fun parseNeteaseAlbumDetailResponse(
    raw: String,
    coverFallback: String?,
    errors: NeteaseCollectionResponseErrors
): ParsedNeteaseCollectionDetail {
    val root = requireNeteaseOkRoot(raw, errors)
    val al = root.optJSONObject("album") ?: error(errors.missingNode("album"))
    val cover = resolveNeteaseCollectionCoverUrl(
        primary = al.optString("picUrl", ""),
        fallback = coverFallback
    )
    val header = NeteaseCollectionHeader(
        id = al.optLong("id"),
        name = al.optString("name"),
        coverUrl = cover,
        playCount = 0L,
        trackCount = al.optInt("size", 0),
        isAlbum = true
    )
    return ParsedNeteaseCollectionDetail(
        header = header,
        tracks = parseNeteaseCollectionTracks(root.optJSONArray("songs"), coverFallback = cover)
    )
}

internal fun parseNeteaseSongDetailResponse(
    raw: String,
    errors: NeteaseCollectionResponseErrors
): List<SongItem> {
    val root = requireNeteaseOkRoot(raw, errors)
    return parseNeteaseCollectionTracks(root.optJSONArray("songs"))
}

private fun requireNeteaseOkRoot(raw: String, errors: NeteaseCollectionResponseErrors): JSONObject {
    val root = JSONObject(raw)
    val code = root.optInt("code", -1)
    require(code == 200) { errors.apiCode(code) }
    return root
}

private fun parseNeteaseCollectionTracks(
    tracks: JSONArray?,
    coverFallback: String? = null
): List<SongItem> {
    if (tracks == null) return emptyList()
    val list = mutableListOf<SongItem>()
    for (i in 0 until tracks.length()) {
        val t = tracks.optJSONObject(i) ?: continue
        parseNeteaseCollectionSong(t, coverFallback)?.let { list.add(it) }
    }
    return list
}

private fun parseNeteaseTrackIds(trackIds: JSONArray?): List<Long> {
    if (trackIds == null) return emptyList()
    val ids = mutableListOf<Long>()
    for (i in 0 until trackIds.length()) {
        val id = trackIds.optJSONObject(i)?.optLong("id", 0L) ?: 0L
        if (id != 0L) ids.add(id)
    }
    return ids
}

private fun parseNeteaseCollectionSong(
    t: JSONObject,
    coverFallback: String?
): SongItem? {
    val id = t.optLong("id", 0L)
    val name = t.optString("name", "")
    if (id == 0L || name.isBlank()) return null

    val artistItems = parseNeteaseArtistSummaries(t.optJSONArray("ar"))
    val al = t.optJSONObject("al") ?: t.optJSONObject("album") ?: JSONObject()
    val cover = resolveNeteaseCollectionCoverUrl(
        primary = al.optString("picUrl", ""),
        fallback = coverFallback
    ).takeIf { it.isNotBlank() }

    return SongItem(
        id = id,
        name = name,
        artist = artistItems.joinToString(" / ") { it.name },
        album = "Netease${al.optString("name", "")}",
        albumId = al.optLong("id", 0L),
        durationMs = t.optLong("dt", 0L),
        coverUrl = cover,
        originalCoverUrl = cover,
        channelId = "netease",
        audioId = id.toString(),
        neteaseArtists = artistItems,
        subtitle = parseNeteaseSongSubtitle(t)
    )
}

internal fun resolveNeteasePlaylistDisplayHeader(
    playlist: PlaylistSummary,
    detailHeader: NeteaseCollectionHeader,
    freshRadarHeader: PlaylistSummary?,
    cachedRadarHeader: CachedNeteasePlaylistHeader?
): NeteaseCollectionHeader {
    if (!isNeteaseRadarPlaylist(playlist.id)) return detailHeader
    val fallbackHeader = cachedRadarHeader?.toNeteaseCollectionHeader(playlist)
        ?: applyNeteaseRadarPlaylistHeader(playlist, detailHeader)
    return freshRadarHeader?.let { header ->
        applyNeteaseRadarPlaylistHeader(header, fallbackHeader)
    } ?: fallbackHeader
}

internal fun matchingNeteaseRadarCacheHeader(
    cached: CachedNeteasePlaylistDetail?,
    playlistId: Long,
    expectedRadarCacheContext: String
): CachedNeteasePlaylistHeader? {
    return cached
        ?.takeIf { cache ->
            !isNeteaseRadarPlaylist(playlistId) ||
                cache.radarCacheContext == expectedRadarCacheContext
        }
        ?.header
}
