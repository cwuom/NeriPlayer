package moe.ouom.neriplayer.ui.screen.local

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.library.localSongPrimaryArtist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalFolderTree
import moe.ouom.neriplayer.data.model.library.LocalLibrarySnapshot
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.host.LibrarySelectedItem
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.tab.library.toEntry
import moe.ouom.neriplayer.util.format.formatTotalDuration

/**
 * 本地专辑、本地文件夹和扫描结果页在媒体库导航里的落点
 *
 * 页面内容每次都从曲库快照现算：歌曲被移除、标签读完导致归类变化，打开着的页面会跟着更新
 */
@Composable
internal fun LocalLibraryDetailScene(
    item: LibrarySelectedItem,
    onBack: () -> Unit,
    onOpen: (LibrarySelectedItem) -> Unit,
    onNavigateUpTo: (LibrarySelectedItem) -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    if (item == LibrarySelectedItem.LocalImport) {
        LocalAudioImportScene(onClose = onBack)
        return
    }
    val context = LocalContext.current
    val snapshot by AppContainer.localLibraryRepo.snapshot.collectAsStateWithLifecycle()
    val library = snapshot
    if (library == null) {
        LocalLibraryLoadingScreen(onBack)
        return
    }
    val collection = remember(library, item, context) {
        when (item) {
            is LibrarySelectedItem.LocalAlbum ->
                localAlbumCollection(context, item, library.resolveAlbum(item.albumKey, item.anchorSongKey))
            is LibrarySelectedItem.LocalFolder -> localFolderCollection(context, item.path, library.folders)
            else -> error("not a local library item: $item")
        }
    }
    val songIndex = remember(library) { LocalLibrarySongIndex(library) }
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val navigation = remember(onBack, onOpen, onNavigateUpTo, onSongClick) {
        LocalSongCollectionNavigation(
            onBack = onBack,
            onOpenArtist = { onOpen(LibrarySelectedItem.LocalArtist(it)) },
            onOpenFolder = { onOpen(LibrarySelectedItem.LocalFolder(it)) },
            onNavigateUpToFolder = { onNavigateUpTo(LibrarySelectedItem.LocalFolder(it)) },
            onSongClick = onSongClick
        )
    }
    LocalSongCollectionScreen(
        source = collection,
        destinationsOf = { song ->
            // 已经在专辑里就不再提供“查看专辑”，文件夹同理
            LocalSongDestinations(
                artist = localSongPrimaryArtist(song, unknownArtist),
                album = songIndex.albumOf(song)
                    ?.takeIf { item is LibrarySelectedItem.LocalFolder && !it.isUnknown }
                    ?.let { album -> { onOpen(LibrarySelectedItem.LocalAlbum(album.key, song.stableKey())) } },
                folder = songIndex.folderOf(song)
                    ?.takeIf { item is LibrarySelectedItem.LocalAlbum }
                    ?.let { path -> { onOpen(LibrarySelectedItem.LocalFolder(path)) } }
            )
        },
        navigation = navigation,
        offlineMode = offlineMode
    )
}

@Composable
private fun LocalLibraryLoadingScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize()) {
        HapticIconButton(onClick = onBack, modifier = Modifier.statusBarsPadding()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(CoreCommonR.string.action_back))
        }
        CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
}

/** 一首歌属于哪张专辑、在哪个目录；第一次有人打开歌曲菜单时才建索引 */
private class LocalLibrarySongIndex(library: LocalLibrarySnapshot) {
    private val albums: Map<String, LocalAlbumSummary> by lazy {
        buildMap {
            library.albums.forEach { album -> album.songs.forEach { putIfAbsent(it.stableKey(), album) } }
        }
    }
    private val folders: Map<String, String> by lazy {
        buildMap {
            library.folders.folders.forEach { node -> node.songs.forEach { putIfAbsent(it.stableKey(), node.path) } }
        }
    }

    fun albumOf(song: SongItem): LocalAlbumSummary? = albums[song.stableKey()]

    fun folderOf(song: SongItem): String? = folders[song.stableKey()]
}

internal fun localAlbumCollection(
    context: Context,
    item: LibrarySelectedItem.LocalAlbum,
    album: LocalAlbumSummary?
): LocalSongCollection {
    val resources = context.resources
    val key = "local-album:${item.albumKey}"
    if (album == null) {
        return LocalSongCollection(
            key = key,
            coverKey = localAlbumCoverKey(item.albumKey),
            coverSongs = emptyList(),
            title = context.getString(AppR.string.local_library_tab_albums),
            subtitle = "",
            metaItems = emptyList(),
            songs = emptyList(),
            entries = emptyList(),
            searchPlaceholder = context.getString(AppR.string.local_album_search_hint),
            emptyText = context.getString(AppR.string.local_album_empty)
        )
    }
    val tracks = album.tracks.distinctBy { it.song.stableKey() }
    val multiDisc = album.discCount > 1
    val entries = ArrayList<LocalCollectionEntry>(tracks.size + album.discCount)
    var currentDisc = Int.MIN_VALUE
    var positionInDisc = 0
    tracks.forEach { track ->
        if (track.discNumber != currentDisc) {
            currentDisc = track.discNumber
            positionInDisc = 0
            if (multiDisc) {
                entries += LocalCollectionEntry.Section(
                    key = "disc:${track.discNumber}",
                    title = context.getString(AppR.string.local_album_disc, track.discNumber),
                    groupsSongs = true
                )
            }
        }
        positionInDisc++
        // 曲目号缺失或者明显不对时按所在位置编号，行首不会空着
        entries += LocalCollectionEntry.Song(track.song, track.trackNumber?.takeIf { it > 0 } ?: positionInDisc)
    }
    val artist = album.displayArtist(context)
    val meta = buildList {
        if (artist.isNotEmpty()) add(PlaylistHeroMeta(text = artist, icon = Icons.Rounded.Person))
        album.year?.let { add(PlaylistHeroMeta(text = it.toString(), icon = Icons.Rounded.CalendarToday)) }
        add(
            PlaylistHeroMeta(
                text = resources.getQuantityString(AppR.plurals.local_album_song_count, tracks.size, tracks.size),
                icon = Icons.Rounded.MusicNote
            )
        )
        if (album.durationMs > 0L) {
            add(PlaylistHeroMeta(text = formatTotalDuration(context, album.durationMs), icon = Icons.Rounded.Schedule))
        }
    }
    return LocalSongCollection(
        key = key,
        coverKey = localAlbumCoverKey(album.key),
        coverSongs = album.songs,
        title = album.displayTitle(context),
        subtitle = meta.joinToString(" · ") { it.text },
        metaItems = meta,
        songs = tracks.map { it.song },
        entries = entries,
        searchPlaceholder = context.getString(AppR.string.local_album_search_hint),
        emptyText = context.getString(AppR.string.local_album_empty),
        sort = LocalCollectionSortProfile.album(album.key),
        subject = album.modSubject(album.displayTitle(context))
    )
}

internal fun localFolderCollection(context: Context, path: String, tree: LocalFolderTree): LocalSongCollection {
    val resources = context.resources
    val node = tree.find(path)
    val otherLocations = path == LOCAL_FOLDER_OTHER_LOCATIONS
    val directSongs = (if (otherLocations) tree.unresolvedSongs else node?.songs.orEmpty()).distinctBy { it.stableKey() }
    val allSongs = if (otherLocations || node == null || node.children.isEmpty()) {
        directSongs
    } else {
        node.allSongs().distinctBy { it.stableKey() }
    }
    val children = node?.children.orEmpty()
    val entries = ArrayList<LocalCollectionEntry>(children.size + directSongs.size + 2)
    // 两种内容都有时才加分组标题，只有歌曲的目录不需要多一行“歌曲”
    val sectioned = children.isNotEmpty() && directSongs.isNotEmpty()
    if (sectioned) {
        entries += LocalCollectionEntry.Section("section:folders", context.getString(AppR.string.local_folder_section_folders))
    }
    children.mapTo(entries) { LocalCollectionEntry.Folder(it.toEntry()) }
    if (sectioned) {
        entries += LocalCollectionEntry.Section("section:songs", context.getString(AppR.string.local_folder_section_songs))
    }
    directSongs.forEachIndexed { index, song -> entries += LocalCollectionEntry.Song(song, index + 1) }
    val durationMs = allSongs.sumOf { it.durationMs.coerceAtLeast(0L) }
    val meta = buildList {
        add(
            PlaylistHeroMeta(
                text = resources.getQuantityString(AppR.plurals.local_album_song_count, allSongs.size, allSongs.size),
                icon = Icons.Rounded.MusicNote
            )
        )
        if (children.isNotEmpty()) {
            add(
                PlaylistHeroMeta(
                    text = resources.getQuantityString(AppR.plurals.local_folder_count, children.size, children.size),
                    icon = Icons.Rounded.Folder
                )
            )
        }
        if (durationMs > 0L) add(PlaylistHeroMeta(text = formatTotalDuration(context, durationMs), icon = Icons.Rounded.Schedule))
    }
    // 每一段只写目录自己的名字；起点在哪个存储上由位置条开头的图标交代，不把整串路径摆出来
    val crumbs = tree.pathFromRoot(path).map { crumb ->
        LocalFolderCrumb(crumb.path, localFolderDisplayName(context, crumb.path, crumb.name))
    }
    return LocalSongCollection(
        key = "local-folder:$path",
        coverKey = localFolderCoverKey(path),
        coverSongs = node?.toEntry()?.coverSongs ?: directSongs,
        title = localFolderDisplayName(context, path, node?.name ?: path.substringAfterLast('/')),
        subtitle = if (otherLocations) {
            context.getString(AppR.string.local_folder_other_locations_hint)
        } else {
            localFolderDisplayPath(context, path)
        },
        metaItems = meta,
        songs = allSongs,
        entries = entries,
        searchPlaceholder = context.getString(AppR.string.local_folder_search_hint),
        emptyText = context.getString(AppR.string.local_folder_empty),
        // 只有一段时面包屑没有可以点的地方，不占这一行
        breadcrumb = if (crumbs.size > 1) crumbs else emptyList(),
        folderPath = path.takeIf { node != null && isRealLocalFolder(it) },
        sort = if (directSongs.isEmpty()) null else LocalCollectionSortProfile.folder(path)
    )
}
