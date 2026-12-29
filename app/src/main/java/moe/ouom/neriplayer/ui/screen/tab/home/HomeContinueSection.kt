package moe.ouom.neriplayer.ui.screen.tab.home

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.playlist.usage.resolveLocalPlaylistUsageId
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.screen.playlist.showingSongs
import moe.ouom.neriplayer.ui.screen.podcast.knownEpisodeCount
import moe.ouom.neriplayer.ui.screen.podcast.podcastEpisodeCount
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.theme.NeriDesign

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

internal fun homeLocalFilesCoverCandidates(downloadedSongs: List<SongItem>): List<SongItem> {
    return downloadedSongs.asSequence()
        .take(HomeDownloadedCoverSourceLimit)
        .filter { it.customCoverUrl.hasHomeCoverValue() || it.coverUrl.hasHomeCoverValue() }
        .take(HomeLocalPlaylistCoverCandidateLimit)
        .toList()
}

private fun String?.hasHomeCoverValue(): Boolean = this?.trim()?.isNotEmpty() == true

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
    CompactContinueShelf(items, listState, modifier) { entry, placement ->
        ContinueSlot(
            ContinueCardModel(
                entry = entry,
                localPlaylist = resolveHomeContinuePlaylist(entry, localPlaylistLookup, LocalContext.current),
                localFilesCoverCandidates = localFilesCoverCandidates,
                offlineMode = offlineMode,
                modifier = placement,
                onEntryClick = onClick
            )
        )
    }
}

private val CompactCardSpacing = 10.dp

/** 首页「继续播放」的两个标签：音乐与播客，默认展示音乐 */
internal enum class HomeContinueTab { MUSIC, PODCAST }

internal fun homeContinueEntriesForTab(
    entries: List<UsageEntry>,
    tab: HomeContinueTab,
    limit: Int = HomeContinueEntryLimit
): List<UsageEntry> = entries.asSequence()
    .filter { isPodcastContinueEntry(it) == (tab == HomeContinueTab.PODCAST) }
    .take(limit)
    .toList()

@Composable
internal fun ContinueTabbedSection(
    entries: List<UsageEntry>,
    localPlaylistLookup: Map<Long, LocalPlaylist>,
    localFilesCoverCandidates: List<SongItem>,
    onClick: (UsageEntry) -> Unit,
    listState: LazyListState,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    podcastEnabled: Boolean = true
) {
    if (!podcastEnabled) {
        val musicEntries = remember(entries) { homeContinueEntriesForTab(entries, HomeContinueTab.MUSIC) }
        if (musicEntries.isNotEmpty()) {
            ContinueSection(
                items = musicEntries,
                localPlaylistLookup = localPlaylistLookup,
                localFilesCoverCandidates = localFilesCoverCandidates,
                onClick = onClick,
                listState = listState,
                offlineMode = offlineMode,
                modifier = modifier
            )
        }
        return
    }
    var selectedTab by rememberSaveable { mutableStateOf(HomeContinueTab.MUSIC) }
    val podcastListState = rememberLazyListState()
    val visibleEntries = remember(entries, selectedTab) { homeContinueEntriesForTab(entries, selectedTab) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeContinueTabs(selected = selectedTab, onSelected = { selectedTab = it })
        if (visibleEntries.isEmpty()) {
            HomeContinueEmptyHint(selectedTab)
        } else {
            ContinueSection(
                items = visibleEntries,
                localPlaylistLookup = localPlaylistLookup,
                localFilesCoverCandidates = localFilesCoverCandidates,
                onClick = onClick,
                listState = if (selectedTab == HomeContinueTab.PODCAST) podcastListState else listState,
                offlineMode = offlineMode
            )
        }
    }
}

@Composable
private fun HomeContinueEmptyHint(tab: HomeContinueTab) {
    Text(
        text = stringResource(
            if (tab == HomeContinueTab.PODCAST) CoreCommonR.string.home_continue_empty_podcast
            else CoreCommonR.string.home_continue_empty_music
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 12.dp)
    )
}

@Composable
private fun HomeContinueTabs(selected: HomeContinueTab, onSelected: (HomeContinueTab) -> Unit) {
    val labels = listOf(
        stringResource(CoreCommonR.string.home_continue_tab_music),
        stringResource(CoreCommonR.string.home_continue_tab_podcast)
    )
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(
            labels = labels,
            selectedIndex = selected.ordinal,
            onSelected = { index -> HomeContinueTab.entries.getOrNull(index)?.let(onSelected) }
        )
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeContinueTab.entries.forEach { tab ->
                HomeContinuePill(
                    label = labels[tab.ordinal],
                    selected = tab == selected,
                    onClick = { onSelected(tab) }
                )
            }
        }
    }
}

@Composable
private fun HomeContinuePill(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        label = "home_continue_tab_container"
    )
    val content by animateColorAsState(
        targetValue = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        label = "home_continue_tab_content"
    )
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(container)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            softWrap = false
        )
    }
}

// 只限制本次手势的横向位移，纵向滚动仍交给首页
private class ContinueColumnScroll(private val state: LazyListState) : NestedScrollConnection {
    private var dragging = false
    private var dragged = 0f

    // 跟随列表处理拖动的时机，避免抬手时还有位移排队，也不限制无障碍翻页
    suspend fun observeDrags() = withContext(Dispatchers.Main.immediate) {
        state.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    dragged = 0f
                    dragging = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> dragging = false
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (!dragging || source != NestedScrollSource.UserInput) return Offset.Zero
        val layout = state.layoutInfo
        val width = layout.visibleItemsInfo.firstOrNull()?.size ?: return Offset.Zero
        val stride = (width + layout.mainAxisItemSpacing).toFloat()
        val next = dragged + available.x
        return Offset(next - next.coerceIn(-stride, stride), 0f)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (dragging && source == NestedScrollSource.UserInput) dragged += consumed.x
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // 松手时消耗横向惯性，让列表直接吸附到最近的一列
        return Velocity(available.x, 0f)
    }
}

@Composable
private fun CompactContinueShelf(
    entries: List<UsageEntry>,
    state: LazyListState,
    modifier: Modifier,
    card: @Composable (UsageEntry, Modifier) -> Unit
) {
    if (entries.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 给名称预留随字号增长的空间，屏幕太窄时改用单列
        val titleSize = MaterialTheme.typography.bodyMedium.fontSize
        val textWidth = with(LocalDensity.current) { titleSize.toDp() * 4 }
        val minWidth = HomeRecordInset + textWidth
        val available = ((maxWidth + CompactCardSpacing) / (minWidth + CompactCardSpacing)).toInt()
        val columns = available.coerceIn(1, entries.size)
        val rows = if (entries.size > columns) 2 else 1
        val groups = remember(entries, rows) { entries.chunked(rows) }
        val visible = minOf(columns, groups.size)
        val width = (maxWidth - CompactCardSpacing * (visible - 1)) / visible
        val columnScroll = remember(state) { ContinueColumnScroll(state) }
        LaunchedEffect(columnScroll) { columnScroll.observeDrags() }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxWidth().nestedScroll(columnScroll),
                horizontalArrangement = Arrangement.spacedBy(CompactCardSpacing),
                flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start)
            ) {
                items(groups, contentType = { HomeContentTypeContinueCard }) { group ->
                    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(CompactCardSpacing)) {
                        group.forEach { entry -> card(entry, Modifier.fillMaxWidth()) }
                    }
                }
            }
            if (groups.size > visible) {
                HomePagerDots(
                    pageCount = groups.size - visible + 1,
                    currentPage = {
                        // 分数密度下末列对齐时，前一列可能仍占一个像素
                        if (state.canScrollBackward && !state.canScrollForward) groups.size - visible
                        else state.firstVisibleItemIndex.coerceAtMost(groups.size - visible)
                    },
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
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

internal fun isPodcastContinueEntry(entry: UsageEntry): Boolean =
    entry.source.equals(PlaylistUsageRepository.SOURCE_NETEASE_PODCAST, ignoreCase = true)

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
    val countText = continueCardCountText(entry)
    val coverUrl = rememberContinueCoverUrl(entry, localPlaylist, localFilesCoverCandidates)
    val subject = { localPlaylist?.modSubject(displayName) ?: entry.modSubject(displayName) }
    ContinueCardSurface(entry, displayName, countText, coverUrl, onClick, onRemove, offlineMode, modifier, subject)
}

@Composable
private fun continueCardCountText(entry: UsageEntry): String =
    if (isPodcastContinueEntry(entry)) {
        podcastEpisodeCount(entry.knownEpisodeCount).ifEmpty { stringResource(CoreCommonR.string.podcast_tab) }
    } else {
        pluralStringResource(AppR.plurals.home_song_count_format, entry.trackCount, entry.trackCount)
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
    return SystemLocalPlaylists.displayName(entry.id, entry.name, context)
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
        playlist = continueCoverPlaylist(localPlaylist, localFilesCoverCandidates),
        preferredCoverUrl = entry.picUrl
    )
}

internal fun continueCoverPlaylist(
    localPlaylist: LocalPlaylist,
    localFilesCoverCandidates: List<SongItem>
): LocalPlaylist {
    if (localPlaylist.id != LocalFilesPlaylist.SYSTEM_ID) return localPlaylist
    return localPlaylist.showingSongs(localFilesCoverCandidates)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCardSurface(
    entry: UsageEntry,
    displayName: String,
    countText: String,
    coverUrl: String?,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    offlineMode: Boolean,
    modifier: Modifier,
    subject: () -> ModSubject?
) {
    val view = LocalView.current
    var showMenu by remember(entry.id, entry.source, entry.subtype) { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val shape = homeRecordShape()
    Box(
        modifier = modifier.clip(shape)
            .combinedClickable(
                interactionSource = interactions,
                onClick = onClick,
                onLongClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showMenu = true
                }
            )
    ) {
        HomeRecordCard(coverUrl, offlineMode, interactions) {
            ContinueCardDetails(displayName, countText, Modifier.weight(1f))
        }
        ContinueRemoveMenu(
            expanded = showMenu,
            onDismiss = { showMenu = false },
            onRemove = {
                showMenu = false
                onRemove()
            },
            subject = subject
        )
    }
}

@Composable
private fun ContinueCardDetails(displayName: String, countText: String, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = displayName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = MaterialTheme.typography.titleSmall.fontWeight,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = countText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1
        )
    }
}

@Composable
private fun ContinueRemoveMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
    subject: () -> ModSubject?
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.continue_playing_remove)) },
            leadingIcon = {
                Icon(imageVector = Icons.Outlined.DeleteForever, contentDescription = null)
            },
            onClick = onRemove
        )
        ModMenuItems(subject(), onDismiss)
    }
}
