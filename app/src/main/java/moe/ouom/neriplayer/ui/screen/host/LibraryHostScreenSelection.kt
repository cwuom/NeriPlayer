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

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.screen.local.LocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.local.LocalLocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.mod.source.LocalModPlaylistOpener
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.ui.screen.podcast.LocalPodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.PodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.recordPodcastOpen
import moe.ouom.neriplayer.ui.screen.podcast.restorePodcastRadio
import moe.ouom.neriplayer.ui.screen.tab.library.roaming.LocalRoamingMixOpener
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

/**
 * 文件夹面包屑点上级目录：上级在返回栈里就退到它那一层，不在（比如从专辑直接跳进深层目录）就原地替换
 */
internal fun libraryParentsAfterNavigatingUp(
    parents: List<LibrarySelectedItem>,
    target: LibrarySelectedItem
): List<LibrarySelectedItem> {
    val index = parents.indexOfLast { it == target }
    return if (index >= 0) parents.take(index) else parents
}

/**
 * 本地专辑、文件夹详情页保存滚动位置和搜索词用的键，其他页面返回 null
 *
 * 从文件夹进专辑、再从专辑进文件夹，同一个文件夹会在返回栈里出现两次，所以键里要带上层级
 */
internal fun LibraryNavigationScene.localLibraryStateKey(): String? = when (item) {
    is LibrarySelectedItem.LocalAlbum -> "local_album:$navigationDepth:${item.albumKey}:${item.anchorSongKey.orEmpty()}"
    is LibrarySelectedItem.LocalFolder -> "local_folder:$navigationDepth:${item.path}"
    LibrarySelectedItem.LocalImport -> "local_import:$navigationDepth"
    else -> null
}

/** 返回栈里所有本地专辑、文件夹的键，包括被盖在下面的 */
internal fun openLocalLibraryStateKeys(
    selected: LibrarySelectedItem?,
    creatorParents: List<LibrarySelectedItem>
): Set<String> = (creatorParents + listOfNotNull(selected))
    .mapIndexedNotNullTo(HashSet()) { depth, item ->
        libraryNavigationScene(item, creatorParents.take(depth)).localLibraryStateKey()
    }

/** 详情页的界面状态；本地专辑、文件夹只在返回栈里保留，关掉后再打开从头开始，不会冒出上次的搜索词 */
@Composable
internal fun rememberLibraryStateHolder(
    selected: LibrarySelectedItem?,
    creatorParents: List<LibrarySelectedItem>
): SaveableStateHolder {
    val stateHolder = rememberSaveableStateHolder()
    val openKeys = remember(selected, creatorParents) { openLocalLibraryStateKeys(selected, creatorParents) }
    val knownKeys = remember { HashSet<String>() }
    LaunchedEffect(openKeys) {
        (knownKeys - openKeys).forEach(stateHolder::removeState)
        knownKeys.clear()
        knownKeys += openKeys
    }
    return stateHolder
}

/** 媒体库各页打开详情的入口都汇到宿主的 [open]，页面本身不用层层传回调 */
@Composable
internal fun LibraryBrowserProviders(
    open: (LibrarySelectedItem) -> Unit, play: (List<SongItem>, Int) -> Unit = { _, _ -> }, content: @Composable () -> Unit
) =
    CompositionLocalProvider(
        LocalLocalLibraryBrowser provides localLibraryBrowser(open),
        LocalModPlaylistOpener provides { open(LibrarySelectedItem.ModSongs(it)) },
        LocalRoamingMixOpener provides { open(roamingMixItem(it)) },
        LocalPodcastOpener provides PodcastOpener({ recordPodcastOpen(it); open(LibrarySelectedItem.NeteasePodcast(it)) }, play),
        content = content
    )

/** 本地页的专辑、文件夹入口统一换算成导航项，再交给宿主自己的打开流程 */
internal fun localLibraryBrowser(open: (LibrarySelectedItem) -> Unit) = LocalLibraryBrowser(
    openAlbum = { album ->
        open(LibrarySelectedItem.LocalAlbum(album.key, album.songs.firstOrNull()?.stableKey()))
    },
    openFolder = { path -> open(LibrarySelectedItem.LocalFolder(path)) },
    openImport = { open(LibrarySelectedItem.LocalImport) }
)

internal fun recordLocalPlaylistOpen(context: Context, playlist: LocalPlaylist) {
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.recordOpen(
            id = playlist.id,
            name = playlist.name,
            picUrl = playlist.displayCoverUrl(context),
            trackCount = playlist.songs.size,
            source = "local"
        )
    }
}

internal fun recordLocalArtistOpen(context: Context, artist: LocalArtistSummary) {
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.recordOpen(
            id = artist.id,
            name = artist.name,
            picUrl = artist.displayCoverUrl(context),
            trackCount = artist.songs.size,
            source = PlaylistUsageRepository.SOURCE_LOCAL_ARTIST
        )
    }
}

internal fun LibrarySelectedItem.Hot.period(): PlaybackStatsPeriod {
    return if (monthly) PlaybackStatsPeriod.MONTH else PlaybackStatsPeriod.WEEK
}

internal fun roamingMixItem(choice: RoamingChoice) =
    LibrarySelectedItem.RoamingMix(choice.feeling?.name, choice.scene?.name, choice.kinds.map { it.key }, choice.sources.toList())

internal fun LibrarySelectedItem.RoamingMix.choice() = RoamingChoice(
    RoamingFeeling.entries.firstOrNull { it.name == feeling }, RoamingScene.entries.firstOrNull { it.name == scene },
    RoamingKind.of(kinds), sources.toSet()
)

internal val librarySelectedItemSaver = mapSaver<LibrarySelectedItem?>(
    save = { item -> item?.saveState().orEmpty() },
    restore = { saved -> restoreSavedByType(saved, librarySelectedItemRestorers) }
)

private fun Map<String, Any?>.savedStrings(key: String): List<String> = (this[key] as? List<*>).orEmpty().filterIsInstance<String>()

private val librarySelectedItemRestorers: Map<String, (Map<String, Any?>) -> LibrarySelectedItem?> = mapOf(
    "local" to { saved -> saved.savedNumber("playlistId")?.toLong()?.let(LibrarySelectedItem::Local) },
    "localArtist" to { saved -> saved.savedNonBlankString("artistName")?.let(LibrarySelectedItem::LocalArtist) },
    "localAlbum" to { saved ->
        saved.savedNonBlankString("albumKey")?.let { LibrarySelectedItem.LocalAlbum(it, saved.savedString("anchorSongKey")) }
    },
    // 多个存储卷并列时的顶层目录路径就是空串，不能当成缺失
    "localFolder" to { saved -> saved.savedString("path")?.let(LibrarySelectedItem::LocalFolder) },
    "localImport" to { LibrarySelectedItem.LocalImport },
    "serverAlbum" to ::restoreServerAlbumItem,
    "serverArtist" to ::restoreServerArtistItem,
    "modPlaylist" to ::restoreModPlaylistItem,
    "hot" to { saved -> LibrarySelectedItem.Hot(saved["monthly"] == true) },
    "roamingMix" to { saved ->
        LibrarySelectedItem.RoamingMix(
            saved.savedString("feeling"), saved.savedString("scene"), saved.savedStrings("kinds"), saved.savedStrings("sources")
        )
    },
    "neteaseAlbum" to { saved -> restoreAlbumSummary(saved.savedMap("album"))?.let(LibrarySelectedItem::NeteaseAlbum) },
    "neteaseCloud" to { LibrarySelectedItem.NeteaseCloud },
    "neteasePodcast" to { saved -> restorePodcastRadio(saved.savedMap("podcast"))?.let(LibrarySelectedItem::NeteasePodcast) },
    "netease" to { saved -> restorePlaylistSummary(saved.savedMap("playlist"))?.let(LibrarySelectedItem::Netease) },
    "neteaseArtist" to { saved -> saved.savedNeteaseArtist()?.let(LibrarySelectedItem::NeteaseArtist) },
    "neteaseArtistAlbum" to ::restoreNeteaseArtistAlbumItem,
    "bili" to { saved -> restoreBiliPlaylist(saved.savedMap("playlist"))?.let(LibrarySelectedItem::Bili) },
    "ytmusic" to { saved -> restoreYouTubeMusicPlaylist(saved.savedMap("playlist"))?.let(LibrarySelectedItem::YouTubeMusic) },
    "biliArtist" to ::restoreBiliUploaderItem,
    "youtubeArtist" to ::restoreYouTubeCreatorItem
)

/** 认不出的类型按专辑处理 */
private fun savedServerCollectionKind(saved: Map<String, Any?>): ServerCollectionKind =
    ServerCollectionKind.entries.firstOrNull { it.name == saved["kind"] } ?: ServerCollectionKind.ALBUM

private fun restoreServerAlbumItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val profileId = saved.savedNonBlankString("profileId") ?: return null
    val albumId = saved.savedNonBlankString("albumId") ?: return null
    return LibrarySelectedItem.ServerAlbum(
        profileId, albumId, saved.savedString("name").orEmpty(), saved.savedString("artist").orEmpty(),
        saved.savedString("coverUrl"), saved.savedNumber("songCount")?.toInt()?.coerceAtLeast(0) ?: 0,
        savedServerCollectionKind(saved)
    )
}

private fun restoreModPlaylistItem(saved: Map<String, Any?>): LibrarySelectedItem? {
    val modId = saved.savedNonBlankString("modId") ?: return null
    val playlistId = saved.savedNonBlankString("playlistId") ?: return null
    return LibrarySelectedItem.ModSongs(
        modId, playlistId, saved.savedString("title").orEmpty(), saved.savedString("description").orEmpty(),
        saved.savedString("coverUrl"), editable = saved["editable"] != false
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
