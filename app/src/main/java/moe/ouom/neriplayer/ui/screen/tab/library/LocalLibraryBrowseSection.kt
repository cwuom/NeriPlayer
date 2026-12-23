package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalTagIndexProgress
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.local.LocalFolderImportActions
import moe.ouom.neriplayer.ui.screen.local.LocalFolderRemovalDialog
import moe.ouom.neriplayer.ui.screen.local.LocalLocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.local.displayArtist
import moe.ouom.neriplayer.ui.screen.local.displayTitle
import moe.ouom.neriplayer.ui.screen.local.isRealLocalFolder
import moe.ouom.neriplayer.ui.screen.local.localAlbumCoverKey
import moe.ouom.neriplayer.ui.screen.local.localFolderCoverKey
import moe.ouom.neriplayer.ui.screen.local.localFolderDisplayName
import moe.ouom.neriplayer.ui.screen.local.localFolderParentDisplayPath
import moe.ouom.neriplayer.ui.screen.local.rememberLocalFolderImportActions
import moe.ouom.neriplayer.ui.screen.local.rememberLocalSongsCoverUrl
import moe.ouom.neriplayer.ui.screen.mod.place.modClickable
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

/** 本地页“专辑”“文件夹”两个分类共用的状态；不在这两个分类时不创建，也就不会去聚合曲库 */
@Stable
internal class LocalLibraryBrowseState(
    val category: Int,
    /** null 表示曲库还在聚合，这时既不能显示内容也不能显示“空” */
    val albums: List<LocalAlbumSummary>?,
    val folders: List<LocalFolderEntry>?,
    val searching: Boolean,
    val indexProgress: LocalTagIndexProgress,
    val sortMode: LocalLibrarySortMode,
    val sortModes: List<LocalLibrarySortMode>,
    val onSortModeChange: (LocalLibrarySortMode) -> Unit,
    /** 只有「文件夹」能添加音乐，专辑是从这些歌曲里归类出来的 */
    val importActions: LocalFolderImportActions? = null
) {
    val showingAlbums: Boolean get() = category == LOCAL_CATEGORY_ALBUM
}

@Composable
internal fun rememberLocalLibraryBrowseState(category: Int, query: String): LocalLibraryBrowseState? {
    if (category != LOCAL_CATEGORY_ALBUM && category != LOCAL_CATEGORY_FOLDER) return null
    val context = LocalContext.current
    val repository = AppContainer.localLibraryRepo
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val indexProgress by repository.indexProgress.collectAsStateWithLifecycle()
    var albumSortMode by rememberSaveable {
        mutableStateOf(readLocalLibrarySortMode(context, KEY_LOCAL_ALBUM_SORT_MODE, LocalAlbumSortModes))
    }
    var folderSortMode by rememberSaveable {
        mutableStateOf(readLocalLibrarySortMode(context, KEY_LOCAL_FOLDER_SORT_MODE, LocalFolderSortModes))
    }
    val showingAlbums = category == LOCAL_CATEGORY_ALBUM
    val albums by produceState<List<LocalAlbumSummary>?>(null, snapshot, query, albumSortMode, showingAlbums) {
        val library = snapshot
        value = if (!showingAlbums || library == null) null else withContext(Dispatchers.Default) {
            val matched = filterLocalAlbums(
                library.albums, query, { it.displayTitle(context) }, { it.displayArtist(context) }
            )
            sortLocalAlbums(matched, albumSortMode)
        }
    }
    val folders by produceState<List<LocalFolderEntry>?>(null, snapshot, query, folderSortMode, showingAlbums) {
        val library = snapshot
        value = if (showingAlbums || library == null) null else withContext(Dispatchers.Default) {
            localFolderEntries(library.folders, query, folderSortMode)
        }
    }
    return LocalLibraryBrowseState(
        category = category,
        albums = albums,
        folders = folders,
        searching = query.isNotBlank(),
        indexProgress = indexProgress,
        sortMode = if (showingAlbums) albumSortMode else folderSortMode,
        sortModes = if (showingAlbums) LocalAlbumSortModes else LocalFolderSortModes,
        onSortModeChange = { mode ->
            if (showingAlbums) albumSortMode = mode else folderSortMode = mode
            persistLocalLibrarySortMode(
                context, if (showingAlbums) KEY_LOCAL_ALBUM_SORT_MODE else KEY_LOCAL_FOLDER_SORT_MODE, mode
            )
        },
        importActions = if (showingAlbums) null else rememberLocalFolderImportActions()
    )
}

/** 「文件夹」菜单里排序选项上方的添加入口 */
@Composable
internal fun LocalFolderImportMenuItems(actions: LocalFolderImportActions, dismiss: () -> Unit) {
    LocalFolderImportMenuItem(Icons.Outlined.CreateNewFolder, CoreCommonR.string.local_playlist_scan_folder) {
        dismiss()
        actions.addFolder()
    }
    LocalFolderImportMenuItem(Icons.Outlined.PhoneAndroid, CoreCommonR.string.local_playlist_scan_global) {
        dismiss()
        actions.scanDevice()
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

@Composable
private fun LocalFolderImportMenuItem(icon: ImageVector, textResId: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(textResId)) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = onClick
    )
}

internal fun LazyListScope.localLibraryBrowseItems(
    state: LocalLibraryBrowseState,
    columnCount: Int,
    offlineMode: Boolean
) {
    if (state.indexProgress.total >= INDEX_PROGRESS_MIN_FILES && state.indexProgress.running) {
        item(key = "local_library_indexing") { LocalLibraryIndexingRow(state.indexProgress) }
    }
    if (state.showingAlbums) {
        val albums = state.albums ?: return
        if (albums.isEmpty()) {
            item(key = "local_album_empty") {
                LocalLibraryEmptyCard(
                    icon = Icons.Filled.Album,
                    titleResId = AppR.string.local_library_album_empty,
                    hintResId = AppR.string.local_library_album_hint,
                    searching = state.searching
                )
            }
        }
        items(
            items = albums.chunked(columnCount),
            key = { row -> row.joinToString(separator = "|") { it.key } },
            contentType = { "local_album_row" }
        ) { rowAlbums ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(LocalAlbumCardSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
            ) {
                rowAlbums.forEach { album ->
                    Box(Modifier.weight(1f)) { LocalAlbumGridCard(album, offlineMode) }
                }
                repeat(columnCount - rowAlbums.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    } else {
        val folders = state.folders ?: return
        if (folders.isEmpty()) {
            item(key = "local_folder_empty") {
                LocalLibraryEmptyCard(
                    icon = Icons.Filled.Folder,
                    titleResId = AppR.string.local_library_folder_empty,
                    hintResId = AppR.string.local_library_folder_hint,
                    searching = state.searching,
                    importActions = state.importActions
                )
            }
        }
        items(folders, key = { "local_folder:${it.path}" }, contentType = { "local_folder_row" }) { entry ->
            LocalFolderEntryRow(entry, offlineMode)
        }
    }
}

/** 文件少的时候标签一眨眼就读完了，进度条闪一下反而干扰 */
private const val INDEX_PROGRESS_MIN_FILES = 40
private val LocalAlbumCardSpacing = 10.dp

@Composable
private fun LocalLibraryIndexingRow(progress: LocalTagIndexProgress) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Text(
            text = stringResource(AppR.string.local_library_indexing, progress.indexed, progress.total),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.size(6.dp))
        LinearProgressIndicator(
            progress = { progress.indexed.toFloat() / progress.total.coerceAtLeast(1) },
            strokeCap = StrokeCap.Round,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun LocalLibraryEmptyCard(
    icon: ImageVector,
    titleResId: Int,
    hintResId: Int,
    searching: Boolean,
    importActions: LocalFolderImportActions? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp)
    ) {
        LocalLibraryPlaceholderTile(icon, iconSize = 36.dp, modifier = Modifier.size(84.dp))
        Spacer(Modifier.size(16.dp))
        Text(
            text = stringResource(if (searching) AppR.string.local_library_search_empty else titleResId),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.size(4.dp))
        Text(
            text = stringResource(if (searching) AppR.string.local_library_search_empty_hint else hintResId),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (importActions != null && !searching) {
            Spacer(Modifier.size(20.dp))
            HapticButton(onClick = importActions.addFolder) {
                Text(stringResource(CoreCommonR.string.local_playlist_scan_folder))
            }
            HapticTextButton(onClick = importActions.scanDevice) {
                Text(stringResource(CoreCommonR.string.local_playlist_scan_global))
            }
        }
    }
}

/** 没有封面时的占位：主题色的柔和渐变加一个图标，比一块灰底更像一张唱片 */
@Composable
internal fun LocalLibraryPlaceholderTile(icon: ImageVector, iconSize: Dp, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(neriRoundedShape(12.dp))
            .background(
                Brush.linearGradient(
                    listOf(scheme.primaryContainer.copy(alpha = 0.75f), scheme.tertiaryContainer.copy(alpha = 0.55f))
                )
            )
    ) {
        Icon(icon, contentDescription = null, tint = scheme.onPrimaryContainer.copy(alpha = 0.72f), modifier = Modifier.size(iconSize))
    }
}

@Composable
private fun LocalLibraryCover(
    coverUrl: String?,
    placeholder: ImageVector,
    placeholderIconSize: Dp,
    sizePx: Int,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    if (coverUrl.isNullOrBlank()) {
        LocalLibraryPlaceholderTile(placeholder, placeholderIconSize, modifier)
    } else {
        AsyncImage(
            model = fastScrollableImageRequest(context = context, data = coverUrl, sizePx = sizePx, offlineMode = offlineMode),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(neriRoundedShape(12.dp))
        )
    }
}

@Composable
private fun LocalAlbumGridCard(album: LocalAlbumSummary, offlineMode: Boolean) {
    val context = LocalContext.current
    val browser = LocalLocalLibraryBrowser.current
    val title = remember(album, context) { album.displayTitle(context) }
    val songCount = pluralStringResource(AppR.plurals.local_album_song_count, album.songs.size, album.songs.size)
    val caption = remember(album, context, songCount) {
        // 歌手是找专辑最常用的线索；没有歌手信息的那一组改成显示有多少首
        listOfNotNull(album.displayArtist(context).ifEmpty { songCount }, album.year?.toString()).joinToString(" · ")
    }
    Column(
        modifier = Modifier
            .clip(neriRoundedShape(12.dp))
            .modClickable({ album.modSubject(title) }, Role.Button) {
                context.performHapticFeedback()
                browser?.openAlbum?.invoke(album)
            }
    ) {
        LocalLibraryCover(
            coverUrl = rememberLocalSongsCoverUrl(localAlbumCoverKey(album.key), album.songs),
            placeholder = Icons.Filled.Album,
            placeholderIconSize = 44.dp,
            sizePx = 384,
            offlineMode = offlineMode,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
        )
        Column(Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp, bottom = 4.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                text = caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LocalFolderEntryRow(entry: LocalFolderEntry, offlineMode: Boolean) {
    val context = LocalContext.current
    val browser = LocalLocalLibraryBrowser.current
    val name = remember(entry, context) { localFolderDisplayName(context, entry.path, entry.name) }
    val counts = localFolderCountsText(entry.songCount, entry.folderCount)
    // 名字已经在上面一行，这里只补它在哪：`内部存储 › Music`
    val location = remember(entry, context) {
        if (entry.showLocation || entry.isLocation) localFolderParentDisplayPath(context, entry.path) else null
    }
    var removing by remember(entry.path) { mutableStateOf(false) }
    if (removing) LocalFolderRemovalDialog(entry.path, name, entry.songCount, onDismiss = { removing = false })
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            // 第一行是“现在在哪、一共多少”，垫一层底色和下面的子目录分开
            .padding(bottom = if (entry.isLocation) 4.dp else 0.dp)
            .clip(neriRoundedShape(if (entry.isLocation) 16.dp else 12.dp))
            .background(
                if (entry.isLocation) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f) else Color.Transparent
            )
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = stringResource(AppR.string.local_library_remove),
                onLongClick = if (isRealLocalFolder(entry.path)) ({ removing = true }) else null
            ) {
                context.performHapticFeedback()
                browser?.openFolder?.invoke(entry.path)
            }
            .padding(horizontal = 8.dp, vertical = if (entry.isLocation) 10.dp else 8.dp)
    ) {
        if (entry.isLocation) {
            LocalLibraryPlaceholderTile(Icons.Filled.FolderOpen, iconSize = 26.dp, modifier = Modifier.size(56.dp))
        } else {
            LocalFolderArtwork(entry.path, entry.coverSongs, offlineMode)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            if (entry.isLocation && location != null) {
                Text(
                    text = location,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                text = if (entry.showLocation && location != null) "$location · $counts" else counts,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

/** 封面右下角叠一枚文件夹角标：一眼能看出这是目录，又保留了里面歌曲的样子 */
@Composable
internal fun LocalFolderArtwork(path: String, coverSongs: List<SongItem>, offlineMode: Boolean, size: Dp = 56.dp) {
    val coverUrl = rememberLocalSongsCoverUrl(localFolderCoverKey(path), coverSongs)
    Box(Modifier.size(size)) {
        LocalLibraryCover(
            coverUrl = coverUrl,
            placeholder = Icons.Filled.Folder,
            placeholderIconSize = size * 0.46f,
            sizePx = 168,
            offlineMode = offlineMode,
            modifier = Modifier.fillMaxSize()
        )
        if (!coverUrl.isNullOrBlank()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(size * 0.36f)
                    .clip(neriRoundedShape(6.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            ) {
                Icon(
                    Icons.Filled.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(size * 0.24f)
                )
            }
        }
    }
}

@Composable
internal fun localFolderCountsText(songCount: Int, folderCount: Int): String {
    val songs = pluralStringResource(AppR.plurals.local_album_song_count, songCount, songCount)
    if (folderCount <= 0) return songs
    return songs + " · " + pluralStringResource(AppR.plurals.local_folder_count, folderCount, folderCount)
}
