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

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import androidx.compose.runtime.saveable.mapSaver
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.ui.util.SAVED_TYPE_KEY
import moe.ouom.neriplayer.ui.util.restoreSavedByType
import moe.ouom.neriplayer.ui.util.savedMap
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.savedString
import moe.ouom.neriplayer.ui.util.toSaveMap
import moe.ouom.neriplayer.ui.util.restoreBiliPlaylist
import moe.ouom.neriplayer.ui.util.restoreAlbumSummary
import moe.ouom.neriplayer.ui.util.restorePlaylistSummary
import moe.ouom.neriplayer.ui.util.restoreYouTubeMusicPlaylist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum as MusicServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist as MusicServerArtist

@Parcelize
sealed class LibrarySelectedItem : Parcelable {
    internal abstract fun saveState(): Map<String, Any?>

    @Parcelize
    data class Local(val playlistId: Long) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "local", "playlistId" to playlistId)
    }
    @Parcelize
    data class LocalArtist(val artistName: String) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "localArtist", "artistName" to artistName)
    }
    @Parcelize
    data class ServerAlbum(
        val profileId: String,
        val albumId: String,
        val name: String,
        val artist: String,
        val coverUrl: String?,
        val songCount: Int
    ) : LibrarySelectedItem() {
        fun summary() = MusicServerAlbum(profileId, albumId, name, artist, coverUrl, songCount)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "serverAlbum", "profileId" to profileId, "albumId" to albumId,
            "name" to name, "artist" to artist, "coverUrl" to coverUrl, "songCount" to songCount
        )
    }
    @Parcelize
    data class ServerArtist(
        val profileId: String,
        val artistId: String,
        val name: String,
        val coverUrl: String?,
        val albumCount: Int,
        val fallbackCoverUrl: String? = null
    ) : LibrarySelectedItem() {
        fun summary() = MusicServerArtist(profileId, artistId, name, coverUrl, albumCount, fallbackCoverUrl)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "serverArtist", "profileId" to profileId, "artistId" to artistId,
            "name" to name, "coverUrl" to coverUrl, "albumCount" to albumCount
        ).apply { fallbackCoverUrl?.let { put("fallbackCoverUrl", it) } }
    }
    @Parcelize
    data class Hot(val monthly: Boolean) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "hot", "monthly" to monthly)
    }
    @Parcelize
    data class Netease(val playlist: PlaylistSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "netease", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class NeteaseAlbum(val album: AlbumSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseAlbum", "album" to album.toSaveMap())
    }
    @Parcelize
    data object NeteaseCloud : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseCloud")
    }
    @Parcelize
    data class NeteaseArtist(val artist: NeteaseArtistSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteaseArtist",
            "artistId" to artist.id,
            "artistName" to artist.name
        )
    }
    @Parcelize
    data class NeteaseArtistAlbum(
        val artist: NeteaseArtistSummary,
        val album: AlbumSummary
    ) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteaseArtistAlbum",
            "artistId" to artist.id,
            "artistName" to artist.name,
            "album" to album.toSaveMap()
        )
    }
    @Parcelize
    data class Bili(val playlist: BiliPlaylist) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "bili", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class YouTubeMusic(val playlist: YouTubeMusicPlaylist) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "ytmusic", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class BiliUploader(val uploader: BiliUploaderSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "biliArtist",
            "mid" to uploader.mid,
            "name" to uploader.name,
            "avatar" to uploader.avatarUrl
        )
    }
    @Parcelize
    data class YouTubeCreator(
        val browseId: String,
        val title: String,
        val subtitle: String,
        val coverUrl: String
    ) : LibrarySelectedItem() {
        fun summary() = YouTubeMusicCreatorSummary(browseId, title, subtitle, coverUrl)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "youtubeArtist",
            "browseId" to browseId,
            "title" to title,
            "subtitle" to subtitle,
            "coverUrl" to coverUrl
        )
    }
}

internal val LibrarySelectedItem?.navigationDepth: Int
    get() = when (this) {
        null -> 0
        is LibrarySelectedItem.NeteaseArtistAlbum -> 2
        else -> 1
    }

internal data class LibraryNavigationScene(
    val item: LibrarySelectedItem?,
    val navigationDepth: Int
)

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

internal enum class LibraryScrollSource {
    Local,
    Favorite,
    NeteasePlaylist,
    NeteaseAlbum,
    YouTubeMusic,
    Bili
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
