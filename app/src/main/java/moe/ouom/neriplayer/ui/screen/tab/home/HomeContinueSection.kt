package moe.ouom.neriplayer.ui.screen.tab.home

import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.core.download.policy.toPlaybackSongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.playlist.usage.resolveLocalPlaylistUsageId
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest
import moe.ouom.neriplayer.R as AppR

internal const val HomeContinueEntryLimit = 12
internal const val HomeLocalPlaylistCoverCandidateLimit = 24
private const val HomeDownloadedCoverSourceLimit = 64

private class ContinueCardModel(
    val entry: UsageEntry,
    val localPlaylist: LocalPlaylist?,
    val localFilesCoverCandidates: List<SongItem>,
    val offlineMode: Boolean,
    val modifier: Modifier,
    onEntryClick: (UsageEntry) -> Unit
) {
    val onClick: () -> Unit = { onEntryClick(entry) }
    val onRemove: () -> Unit = { removeHomeContinueEntry(entry) }
}

internal fun shouldShowHomeContinueSection(
    showContinueCard: Boolean,
    usageLoaded: Boolean,
    hasUsage: Boolean
): Boolean = showContinueCard && (!usageLoaded || hasUsage)

internal fun shouldResolveHomeContinueLocalCoverFallback(
    persistedCoverUrl: String?,
    localPlaylist: LocalPlaylist?
): Boolean = localPlaylist != null && shouldValidateHomeContinueCoverReference(persistedCoverUrl)

internal fun shouldValidateHomeContinueCoverReference(
    persistedCoverUrl: String?
): Boolean {
    val normalized = persistedCoverUrl?.trim().orEmpty()
    return normalized.isEmpty() ||
        (!normalized.startsWith("http://", ignoreCase = true) &&
            !normalized.startsWith("https://", ignoreCase = true))
}

internal fun homeLocalFilesCoverCandidates(
    downloadedSongs: List<DownloadedSong>
): List<SongItem> {
    return downloadedSongs.asSequence()
        .take(HomeDownloadedCoverSourceLimit)
        .filter(DownloadedSong::hasHomeCover)
        .take(HomeLocalPlaylistCoverCandidateLimit)
        .map(DownloadedSong::toPlaybackSongItem)
        .toList()
}

private fun DownloadedSong.hasHomeCover(): Boolean {
    if (customCoverUrl.hasHomeCoverValue()) return true
    if (coverPath.hasHomeCoverValue()) return true
    return coverUrl.hasHomeCoverValue()
}

private fun String?.hasHomeCoverValue(): Boolean = this?.trim()?.isNotEmpty() == true

/**
 * 和雷达歌单同一套横向卡片：固定卡宽、自由滚动，滚动位置由宿主持有，离开首页再回来仍停在原处
 */
@Composable
internal fun ContinueSection(
    items: List<UsageEntry>,
    localPlaylistLookup: Map<Long, LocalPlaylist>,
    localFilesCoverCandidates: List<SongItem>,
    onClick: (UsageEntry) -> Unit,
    listState: LazyListState,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val cardModifier = Modifier.width(homeShelfCardWidth(currentWindowWidthDp()))
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = HomeShelfContentPadding),
        horizontalArrangement = Arrangement.spacedBy(HomeShelfCardSpacing)
    ) {
        items(items = items, contentType = { HomeContentTypeContinueCard }) { entry ->
            ContinueSlot(
                ContinueCardModel(
                    entry = entry,
                    localPlaylist = resolveHomeContinuePlaylist(entry, localPlaylistLookup, LocalContext.current),
                    localFilesCoverCandidates = localFilesCoverCandidates,
                    offlineMode = offlineMode,
                    modifier = cardModifier,
                    onEntryClick = onClick
                )
            )
        }
    }
}

@Composable
private fun ContinueSlot(model: ContinueCardModel) {
    ContinueCard(
        entry = model.entry,
        localPlaylist = model.localPlaylist,
        localFilesCoverCandidates = model.localFilesCoverCandidates,
        onClick = model.onClick,
        onRemove = model.onRemove,
        offlineMode = model.offlineMode,
        modifier = model.modifier
    )
}

internal fun resolveHomeContinuePlaylist(
    entry: UsageEntry,
    lookup: Map<Long, LocalPlaylist>,
    context: Context? = null
): LocalPlaylist? {
    if (entry.source != PlaylistUsageRepository.SOURCE_LOCAL) return null
    return lookup[entry.id] ?: lookup[resolveLocalPlaylistUsageId(entry, context)]
}

private fun removeHomeContinueEntry(entry: UsageEntry) {
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.removeEntry(entry.id, entry.source, entry.subtype)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(
    entry: UsageEntry,
    localPlaylist: LocalPlaylist?,
    localFilesCoverCandidates: List<SongItem>,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val displayName = rememberContinueDisplayName(entry)
    val coverUrl = rememberContinueCoverUrl(entry, localPlaylist, localFilesCoverCandidates)
    ContinueCardSurface(entry, displayName, coverUrl, onClick, onRemove, offlineMode, modifier)
}

@Composable
private fun rememberContinueDisplayName(entry: UsageEntry): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(entry.id, entry.name, entry.source, configuration) {
        resolveContinueDisplayName(entry, context)
    }
}

private fun resolveContinueDisplayName(entry: UsageEntry, context: Context): String {
    return resolvedSystemPlaylistName(entry, context) ?: entry.name
}

private fun resolvedSystemPlaylistName(entry: UsageEntry, context: Context): String? {
    return SystemLocalPlaylists.resolve(entry.id, entry.name, context)?.currentName
}

@Composable
private fun rememberContinueCoverUrl(
    entry: UsageEntry,
    localPlaylist: LocalPlaylist?,
    localFilesCoverCandidates: List<SongItem>
): String? {
    val resolved = if (localPlaylist == null) {
        null
    } else {
        rememberContinueLocalCover(entry, localPlaylist, localFilesCoverCandidates)
    }
    return selectContinueCoverUrl(resolved, entry.picUrl)
}

internal fun selectContinueCoverUrl(resolved: String?, persisted: String?): String? {
    val usableResolved = resolved?.takeIf(String::isNotBlank)
    return usableResolved ?: persisted?.takeIf(String::isNotBlank)
}

@Composable
private fun rememberContinueLocalCover(
    entry: UsageEntry,
    localPlaylist: LocalPlaylist,
    localFilesCoverCandidates: List<SongItem>
): String? {
    if (!shouldValidateHomeContinueCoverReference(entry.picUrl)) return null
    return rememberPlaylistDisplayCoverUrl(
        playlist = localPlaylist,
        additionalCoverCandidates = coverCandidatesForPlaylist(localPlaylist, localFilesCoverCandidates),
        preferredCoverUrl = entry.picUrl
    )
}

private fun coverCandidatesForPlaylist(
    playlist: LocalPlaylist,
    localFilesCoverCandidates: List<SongItem>
): List<SongItem> {
    return if (playlist.id == LocalFilesPlaylist.SYSTEM_ID) localFilesCoverCandidates else emptyList()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCardSurface(
    entry: UsageEntry,
    displayName: String,
    coverUrl: String?,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    offlineMode: Boolean,
    modifier: Modifier
) {
    val view = LocalView.current
    var showMenu by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .clip(neriRoundedShape(8.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showMenu = true
                }
            )
    ) {
        ContinueCover(displayName, coverUrl, offlineMode)
        ContinueCardDetails(displayName, entry.trackCount)
        ContinueRemoveMenu(
            expanded = showMenu,
            onDismiss = { showMenu = false },
            onRemove = {
                showMenu = false
                onRemove()
            }
        )
    }
}

@Composable
private fun ContinueCover(displayName: String, coverUrl: String?, offlineMode: Boolean) {
    AsyncImage(
        model = fastScrollableImageRequest(
            context = LocalContext.current,
            data = coverUrl,
            sizePx = null,
            offlineMode = offlineMode
        ),
        contentDescription = displayName,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(neriRoundedShape(8.dp))
    )
}

@Composable
private fun ContinueCardDetails(displayName: String, trackCount: Int) {
    Column(modifier = Modifier.padding(6.dp)) {
        Text(
            text = displayName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = pluralStringResource(AppR.plurals.home_song_count_format, trackCount, trackCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun ContinueRemoveMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRemove: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.continue_playing_remove)) },
            leadingIcon = {
                Icon(imageVector = Icons.Outlined.DeleteForever, contentDescription = null)
            },
            onClick = onRemove
        )
    }
}
