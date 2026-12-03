package moe.ouom.neriplayer.ui.screen.host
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
 * File: moe.ouom.neriplayer.ui.screen.host/LibraryHostScreen
 * Created: 2025/1/17
 */

import androidx.compose.runtime.saveable.mapSaver
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.ui.util.restoreSavedByType
import moe.ouom.neriplayer.ui.util.savedMap
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.savedString
import moe.ouom.neriplayer.ui.util.restoreBiliPlaylist
import moe.ouom.neriplayer.ui.util.restoreAlbumSummary
import moe.ouom.neriplayer.ui.util.restorePlaylistSummary
import moe.ouom.neriplayer.ui.util.restoreYouTubeMusicPlaylist

internal val LibrarySelectedItem?.navigationDepth: Int
    get() = when (this) {
        null -> 0
        is LibrarySelectedItem.NeteaseArtistAlbum -> 2
        else -> 1
    }

internal fun libraryNavigationScene(
    item: LibrarySelectedItem?,
    creatorParents: List<LibrarySelectedItem>
): LibraryNavigationScene = LibraryNavigationScene(
    item = item,
    navigationDepth = if (item == null) 0 else item.navigationDepth + creatorParents.size
)

internal fun libraryDetailBackTarget(current: LibrarySelectedItem?): LibrarySelectedItem? =
    when (current) {
        is LibrarySelectedItem.NeteaseArtistAlbum -> LibrarySelectedItem.NeteaseArtist(current.artist)
        else -> null
    }

/** 与 closeSelectedDetail 的结果一致，供预测性返回提前展示上一层 */
internal fun resolveLibraryBackScene(
    selected: LibrarySelectedItem?,
    creatorParents: List<LibrarySelectedItem>
): LibraryNavigationScene {
    val parent = creatorParents.lastOrNull()
    return if (parent != null) {
        libraryNavigationScene(parent, creatorParents.dropLast(1))
    } else {
        libraryNavigationScene(libraryDetailBackTarget(selected), creatorParents)
    }
}

internal fun LibrarySelectedItem.Hot.period(): PlaybackStatsPeriod {
    return if (monthly) PlaybackStatsPeriod.MONTH else PlaybackStatsPeriod.WEEK
}

internal val librarySelectedItemSaver = mapSaver<LibrarySelectedItem?>(
    save = { item -> item?.saveState().orEmpty() },
    restore = { saved -> restoreSavedByType(saved, librarySelectedItemRestorers) }
)

private val librarySelectedItemRestorers: Map<String, (Map<String, Any?>) -> LibrarySelectedItem?> = mapOf(
    "local" to { saved -> saved.savedNumber("playlistId")?.toLong()?.let(LibrarySelectedItem::Local) },
    "localArtist" to { saved -> saved.savedNonBlankString("artistName")?.let(LibrarySelectedItem::LocalArtist) },
    "serverAlbum" to ::restoreServerAlbumItem,
    "serverArtist" to ::restoreServerArtistItem,
    "hot" to { saved -> LibrarySelectedItem.Hot(saved["monthly"] == true) },
    "neteaseAlbum" to { saved -> restoreAlbumSummary(saved.savedMap("album"))?.let(LibrarySelectedItem::NeteaseAlbum) },
    "neteaseCloud" to { LibrarySelectedItem.NeteaseCloud },
    "netease" to { saved -> restorePlaylistSummary(saved.savedMap("playlist"))?.let(LibrarySelectedItem::Netease) },
    "neteaseArtist" to { saved -> saved.savedNeteaseArtist()?.let(LibrarySelectedItem::NeteaseArtist) },
    "neteaseArtistAlbum" to ::restoreNeteaseArtistAlbumItem,
    "bili" to { saved -> restoreBiliPlaylist(saved.savedMap("playlist"))?.let(LibrarySelectedItem::Bili) },
    "ytmusic" to { saved -> restoreYouTubeMusicPlaylist(saved.savedMap("playlist"))?.let(LibrarySelectedItem::YouTubeMusic) },
    "biliArtist" to ::restoreBiliUploaderItem,
    "youtubeArtist" to ::restoreYouTubeCreatorItem
)

private fun restoreServerAlbumItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val profileId = saved.savedNonBlankString("profileId") ?: return null
    val albumId = saved.savedNonBlankString("albumId") ?: return null
    return LibrarySelectedItem.ServerAlbum(
        profileId, albumId, saved.savedString("name").orEmpty(), saved.savedString("artist").orEmpty(),
        saved.savedString("coverUrl"), saved.savedNumber("songCount")?.toInt()?.coerceAtLeast(0) ?: 0
    )
}

private fun restoreServerArtistItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val profileId = saved.savedNonBlankString("profileId") ?: return null
    val artistId = saved.savedNonBlankString("artistId") ?: return null
    return LibrarySelectedItem.ServerArtist(
        profileId, artistId, saved.savedString("name").orEmpty(), saved.savedString("coverUrl"),
        saved.savedNumber("albumCount")?.toInt()?.coerceAtLeast(0) ?: 0, saved.savedString("fallbackCoverUrl")
    )
}

private fun restoreNeteaseArtistAlbumItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val artist = saved.savedNeteaseArtist() ?: return null
    val album = restoreAlbumSummary(saved.savedMap("album")) ?: return null
    return LibrarySelectedItem.NeteaseArtistAlbum(artist, album)
}

private fun restoreBiliUploaderItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val mid = saved.savedNumber("mid")?.toLong()?.takeIf { it > 0 } ?: return null
    val name = saved.savedNonBlankString("name") ?: return null
    return LibrarySelectedItem.BiliUploader(BiliUploaderSummary(mid, name, saved.savedString("avatar").orEmpty()))
}

private fun restoreYouTubeCreatorItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val browseId = saved.savedNonBlankString("browseId") ?: return null
    val title = saved.savedNonBlankString("title") ?: return null
    return LibrarySelectedItem.YouTubeCreator(
        browseId = browseId,
        title = title,
        subtitle = saved.savedString("subtitle").orEmpty(),
        coverUrl = saved.savedString("coverUrl").orEmpty()
    )
}

private fun Map<String, Any?>.savedNeteaseArtist(): NeteaseArtistSummary? {
    val id = savedNumber("artistId")?.toLong()?.takeIf { it > 0L } ?: return null
    val name = savedNonBlankString("artistName") ?: return null
    return NeteaseArtistSummary(id = id, name = name)
}
