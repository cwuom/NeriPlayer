package moe.ouom.neriplayer.ui.screen.local

import android.content.ClipData
import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.library.LOCAL_FOLDER_TREE_TOP_PATH
import moe.ouom.neriplayer.data.local.library.LocalStorageVolume
import moe.ouom.neriplayer.data.local.library.localDirectoryVolumeRoot
import moe.ouom.neriplayer.data.local.library.localStorageVolumeOf
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernListItemSurface
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListPrimaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListSecondaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListTertiaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistReadableAccentColor
import moe.ouom.neriplayer.ui.screen.tab.library.LocalFolderArtwork
import moe.ouom.neriplayer.ui.screen.tab.library.LocalFolderEntry
import moe.ouom.neriplayer.ui.screen.tab.library.localFolderCountsText
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

@Composable
internal fun LocalLibrarySongMenu(
    song: SongItem,
    favorite: Boolean,
    favoriteBusy: Boolean,
    /** 菜单展开时才求值：要在整个曲库里找这首歌属于哪张专辑、哪个文件夹 */
    destinations: () -> LocalSongDestinations,
    onOpenArtist: (String) -> Unit,
    onFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onOpenDetails: () -> Unit,
    onShare: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    @Composable
    fun Item(@StringRes label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
        DropdownMenuItem(
            text = { Text(stringResource(label)) },
            leadingIcon = { Icon(icon, null) },
            enabled = enabled,
            onClick = { expanded = false; onClick() }
        )
    }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Filled.MoreVert, stringResource(CoreCommonR.string.cd_more_actions),
                tint = playlistModernListSecondaryContentColor()
            )
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Item(CoreCommonR.string.local_playlist_play_next, Icons.AutoMirrored.Outlined.PlaylistPlay) {
                PlayerManager.addToQueueNext(song)
            }
            Item(CoreCommonR.string.playlist_add_to_end, Icons.AutoMirrored.Outlined.PlaylistAdd) {
                PlayerManager.addToQueueEnd(song)
            }
            Item(
                label = if (favorite) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add,
                icon = if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                enabled = !favoriteBusy,
                onClick = onFavorite
            )
            Item(CoreCommonR.string.playlist_add_to, Icons.AutoMirrored.Outlined.PlaylistAdd, onClick = onAddToPlaylist)
            val destinations = remember(song) { destinations() }
            destinations.artist?.let { artist ->
                Item(AppR.string.local_song_view_artist, Icons.Outlined.Person) { onOpenArtist(artist) }
            }
            destinations.album?.let { Item(AppR.string.local_song_view_album, Icons.Outlined.Album, onClick = it) }
            destinations.folder?.let { Item(AppR.string.local_song_view_folder, Icons.Outlined.Folder, onClick = it) }
            Item(CoreCommonR.string.local_song_open_details, Icons.Outlined.Info, onClick = onOpenDetails)
            Item(CoreCommonR.string.action_share, Icons.Outlined.Share, onClick = onShare)
            Item(CoreCommonR.string.action_copy_song_info, Icons.Outlined.ContentCopy) {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipEntry(ClipData.newPlainText("", "${song.displayName()}-${song.displayArtist()}"))
                    )
                }
            }
        }
    }
}

/** 多碟专辑的“第 N 碟”、文件夹页的“文件夹 / 歌曲”分组标题 */
@Composable
internal fun LocalCollectionSectionHeader(title: String, coverUrl: String?, offlineMode: Boolean) {
    PlaylistModernListItemSurface(coverUrl, offlineMode) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = playlistReadableAccentColor(),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() }
                .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp)
        )
    }
}

@Composable
internal fun LocalCollectionFolderRow(
    entry: LocalFolderEntry,
    coverUrl: String?,
    offlineMode: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val name = remember(entry, context) { localFolderDisplayName(context, entry.path, entry.name) }
    var removing by remember(entry.path) { mutableStateOf(false) }
    if (removing) LocalFolderRemovalDialog(entry.path, name, entry.songCount, onDismiss = { removing = false })
    PlaylistModernListItemSurface(coverUrl, offlineMode) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.45f)
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    onLongClickLabel = stringResource(AppR.string.local_library_remove),
                    onLongClick = { removing = true }
                ) {
                    context.performHapticFeedback()
                    onClick()
                }
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            LocalFolderArtwork(entry.path, entry.coverSongs, offlineMode, size = 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    color = playlistModernListPrimaryContentColor()
                )
                Text(
                    text = localFolderCountsText(entry.songCount, entry.folderCount),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = playlistModernListSecondaryContentColor()
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = playlistModernListTertiaryContentColor()
            )
        }
    }
}

/**
 * 文件夹页顶部的位置条：一整条圆角胶囊，开头的图标说明在哪个存储上，后面依次是各级目录
 *
 * 前面的每一段都能点回去，最后一段是当前位置；路径比屏幕宽时横向滚动并停在末尾，两端渐隐
 */
@Composable
internal fun LocalFolderBreadcrumb(
    crumbs: List<LocalFolderCrumb>,
    coverUrl: String?,
    offlineMode: Boolean,
    onNavigateUp: (String) -> Unit
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    LaunchedEffect(crumbs, scrollState.maxValue) { scrollState.scrollTo(scrollState.maxValue) }
    PlaylistModernListItemSurface(coverUrl, offlineMode) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp)
                .fillMaxWidth()
                .height(LocalFolderBreadcrumbHeight)
                .clip(neriRoundedShape(LocalFolderBreadcrumbHeight / 2))
                .background(playlistModernListPrimaryContentColor().copy(alpha = 0.06f))
                .horizontalFadingEdges(scrollState)
                .horizontalScroll(scrollState)
                .padding(horizontal = 4.dp)
        ) {
            crumbs.forEachIndexed { index, crumb ->
                if (index > 0) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = playlistModernListTertiaryContentColor().copy(alpha = 0.55f),
                        // 当前位置带底色，箭头贴着它会显得挤，多留一点
                        modifier = Modifier
                            .padding(end = if (index == crumbs.lastIndex) 4.dp else 0.dp)
                            .size(14.dp)
                    )
                }
                LocalFolderCrumbSegment(
                    label = crumb.label,
                    leadingIcon = if (index == 0) localFolderStorageIcon(crumb.path) else null,
                    current = index == crumbs.lastIndex,
                    onClick = {
                        context.performHapticFeedback()
                        onNavigateUp(crumb.path)
                    }
                )
            }
        }
    }
}

@Composable
private fun LocalFolderCrumbSegment(
    label: String,
    leadingIcon: ImageVector?,
    current: Boolean,
    onClick: () -> Unit
) {
    val accent = playlistReadableAccentColor()
    val shape = neriRoundedShape(LocalFolderBreadcrumbHeight / 2)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(LocalFolderBreadcrumbHeight - 8.dp)
            .clip(shape)
            // 当前位置垫一层强调色，一眼能看出“现在在这”
            .background(if (current) accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(enabled = !current, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                leadingIcon,
                contentDescription = null,
                tint = if (current) accent else playlistModernListSecondaryContentColor(),
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
            color = if (current) accent else playlistModernListSecondaryContentColor()
        )
    }
}

/** 位置条开头的图标：手机存储、存储卡，或者同时有好几个存储时的总览 */
private fun localFolderStorageIcon(path: String): ImageVector = when {
    path == LOCAL_FOLDER_TREE_TOP_PATH -> Icons.Outlined.Storage
    localStorageVolumeOf(localDirectoryVolumeRoot(path)) == LocalStorageVolume.REMOVABLE -> Icons.Outlined.SdCard
    localStorageVolumeOf(localDirectoryVolumeRoot(path)) == LocalStorageVolume.PRIMARY -> Icons.Outlined.Smartphone
    else -> Icons.Outlined.Folder
}

/** 内容滚出去的那一侧渐隐，提示还能往那边滑 */
internal fun Modifier.horizontalFadingEdges(scrollState: ScrollState, width: Dp = 24.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = width.toPx()
            if (scrollState.value > 0) {
                drawRect(
                    brush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fade),
                    blendMode = BlendMode.DstIn
                )
            }
            if (scrollState.value < scrollState.maxValue) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Black, Color.Transparent),
                        startX = size.width - fade,
                        endX = size.width
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
        }

private val LocalFolderBreadcrumbHeight = 40.dp

@Composable
internal fun LocalCollectionMessage(@StringRes textResId: Int, coverUrl: String?, offlineMode: Boolean) {
    LocalCollectionMessage(stringResource(textResId), coverUrl, offlineMode)
}

@Composable
internal fun LocalCollectionMessage(text: String, coverUrl: String?, offlineMode: Boolean) {
    PlaylistModernListItemSurface(coverUrl, offlineMode) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
            color = playlistModernListSecondaryContentColor(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp)
        )
    }
}
