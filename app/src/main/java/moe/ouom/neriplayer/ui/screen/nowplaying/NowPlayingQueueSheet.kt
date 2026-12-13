package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.data.identity.stableKey
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.dislikeDisplay
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayItem
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.ui.screen.playlist.rememberFavoriteSongLookup
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportAddedResult
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportCreatedResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import org.burnoutcrew.reorderable.ItemPosition
import org.burnoutcrew.reorderable.ReorderableItem
import org.burnoutcrew.reorderable.SpringDragCancelledAnimation
import org.burnoutcrew.reorderable.rememberReorderableLazyListState
import org.burnoutcrew.reorderable.reorderable
import moe.ouom.neriplayer.R as AppR

private const val QueueSheetMaxHeightFraction = 0.9f
internal val NowPlayingQueueReorderAutoScrollMaxPerFrame = 2.dp
private val QueueReorderDragCancelStiffness = Spring.StiffnessMediumLow
private const val QueueReorderDraggedItemScale = 1.01f

internal data class NowPlayingQueueEntry(
    val key: String,
    val queueIndex: Int,
    val song: SongItem,
    val occurrenceId: String? = null
)

internal fun buildNowPlayingQueueEntries(queue: List<SongItem>): List<NowPlayingQueueEntry> {
    return buildNowPlayingQueueEntriesFromDisplayItems(
        queue.mapIndexed { index, song ->
            PlayerQueueDisplayItem(
                queueIndex = index,
                song = song
            )
        }
    )
}

internal fun buildNowPlayingQueueEntriesFromDisplayItems(
    displayItems: List<PlayerQueueDisplayItem>
): List<NowPlayingQueueEntry> {
    val occurrenceByStableKey = mutableMapOf<String, Int>()
    return displayItems.map { item ->
        val key = item.occurrenceId?.let { "room:$it" } ?: run {
            val stableKey = item.song.stableKey()
            val occurrence = occurrenceByStableKey.getOrDefault(stableKey, 0)
            occurrenceByStableKey[stableKey] = occurrence + 1
            "$occurrence:$stableKey"
        }
        NowPlayingQueueEntry(
            key = key,
            queueIndex = item.queueIndex,
            song = item.song,
            occurrenceId = item.occurrenceId
        )
    }
}

internal fun moveNowPlayingQueueEntry(
    entries: MutableList<NowPlayingQueueEntry>,
    fromKey: String,
    toKey: String
): Boolean {
    val fromIndex = entries.indexOfFirst { it.key == fromKey }
    val toIndex = entries.indexOfFirst { it.key == toKey }
    if (fromIndex == -1 || toIndex == -1 || fromIndex == toIndex) return false
    entries.add(toIndex, entries.removeAt(fromIndex))
    return true
}

internal fun syncNowPlayingQueueEntries(
    entries: MutableList<NowPlayingQueueEntry>,
    sourceEntries: List<NowPlayingQueueEntry>
): Boolean {
    if (entries == sourceEntries) return false
    entries.clear()
    entries.addAll(sourceEntries)
    return true
}

internal fun resolveNowPlayingQueueCurrentIndexAfterReorder(
    queueSize: Int,
    currentIndex: Int,
    currentIndexByKey: Int
): Int {
    if (queueSize <= 0) return -1
    if (currentIndexByKey in 0 until queueSize) return currentIndexByKey
    return currentIndex.coerceIn(0, queueSize - 1)
}

internal fun resolveNowPlayingQueueScrollTarget(
    queueSize: Int,
    currentIndex: Int
): Int? = currentIndex.takeIf { it in 0 until queueSize }

internal fun CoroutineScope.scrollToNowPlayingQueueIndex(
    index: Int,
    queueSize: Int,
    listState: LazyListState
) {
    val target = resolveNowPlayingQueueScrollTarget(queueSize, index) ?: return
    launch { listState.animateScrollToItem(target) }
}

internal fun shouldUpdateNowPlayingQueueScroll(
    targetIndex: Int,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int
): Boolean = firstVisibleItemIndex != targetIndex || firstVisibleItemScrollOffset != 0

internal fun shouldAutoLocateNowPlayingQueue(
    selectionMode: Boolean,
    queueOrderDirty: Boolean
): Boolean = !selectionMode && !queueOrderDirty

internal sealed interface NowPlayingQueueScrollCommand {
    val marksPositioned: Boolean
    suspend fun execute(listState: LazyListState)

    data object Skip : NowPlayingQueueScrollCommand {
        override val marksPositioned = false
        override suspend fun execute(listState: LazyListState) = Unit
    }

    data object AlreadyPositioned : NowPlayingQueueScrollCommand {
        override val marksPositioned = true
        override suspend fun execute(listState: LazyListState) = Unit
    }

    data class Jump(val index: Int) : NowPlayingQueueScrollCommand {
        override val marksPositioned = true
        override suspend fun execute(listState: LazyListState) = listState.scrollToItem(index)
    }

    data class Animate(val index: Int) : NowPlayingQueueScrollCommand {
        override val marksPositioned = true
        override suspend fun execute(listState: LazyListState) = listState.animateScrollToItem(index)
    }
}

internal fun planNowPlayingQueueScroll(
    queueSize: Int,
    currentIndex: Int,
    selectionMode: Boolean,
    queueOrderDirty: Boolean,
    initialPositioned: Boolean,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int
): NowPlayingQueueScrollCommand {
    if (!shouldAutoLocateNowPlayingQueue(selectionMode, queueOrderDirty)) {
        return NowPlayingQueueScrollCommand.Skip
    }
    val target = resolveNowPlayingQueueScrollTarget(queueSize, currentIndex)
        ?: return NowPlayingQueueScrollCommand.Skip
    if (!shouldUpdateNowPlayingQueueScroll(
            target,
            firstVisibleItemIndex,
            firstVisibleItemScrollOffset
        )
    ) {
        return NowPlayingQueueScrollCommand.AlreadyPositioned
    }
    return if (initialPositioned) {
        NowPlayingQueueScrollCommand.Animate(target)
    } else {
        NowPlayingQueueScrollCommand.Jump(target)
    }
}

internal fun isNowPlayingQueueReorderEnabled(
    selectionMode: Boolean,
    allowQueueReorder: Boolean
): Boolean = selectionMode && allowQueueReorder

internal fun shouldShowNowPlayingQueueDragHandle(
    selectionMode: Boolean,
    allowQueueReorder: Boolean
): Boolean = isNowPlayingQueueReorderEnabled(
    selectionMode = selectionMode,
    allowQueueReorder = allowQueueReorder
)

internal fun queueRowScale(isDragging: Boolean): Float =
    if (isDragging) QueueReorderDraggedItemScale else 1f

internal data class NowPlayingRoomQueueMove(val targetId: String, val anchorId: String?, val placement: String)

internal class NowPlayingQueueReorderOwner(sourceEntries: List<NowPlayingQueueEntry>) {
    val entries = mutableStateListOf<NowPlayingQueueEntry>().apply { addAll(sourceEntries) }
    var isDirty by mutableStateOf(false)
        private set
    private var draggedKey: String? = null

    fun move(enabled: Boolean, from: Any?, to: Any?) {
        if (!enabled) return
        val fromKey = from as? String ?: return
        val toKey = to as? String ?: return
        if (moveNowPlayingQueueEntry(entries, fromKey, toKey)) {
            if (!isDirty) draggedKey = fromKey
            isDirty = true
        }
    }

    fun sync(sourceEntries: List<NowPlayingQueueEntry>) {
        if (!isDirty) syncNowPlayingQueueEntries(entries, sourceEntries)
    }

    fun revokeReorder(sourceEntries: List<NowPlayingQueueEntry>) {
        if (!isDirty) return
        isDirty = false
        draggedKey = null
        syncNowPlayingQueueEntries(entries, sourceEntries)
    }

    fun finish(
        enabled: Boolean,
        currentKey: String?,
        currentIndex: Int,
        sourceEntries: List<NowPlayingQueueEntry>,
        commitRoomMove: ((NowPlayingRoomQueueMove) -> Boolean)? = null,
        commit: (List<SongItem>, Int) -> Boolean
    ) {
        if (!enabled) {
            revokeReorder(sourceEntries)
            return
        }
        if (!isDirty) return
        val currentIndexByKey = currentKey
            ?.let { key -> entries.indexOfFirst { it.key == key } }
            ?: -1
        val indexAfterReorder = resolveNowPlayingQueueCurrentIndexAfterReorder(
            queueSize = entries.size,
            currentIndex = currentIndex,
            currentIndexByKey = currentIndexByKey
        )
        val roomMove = roomMove(sourceEntries)
        val reordered = if (roomMove != null && commitRoomMove != null) commitRoomMove(roomMove)
            else commit(entries.map { it.song }, indexAfterReorder)
        isDirty = false
        draggedKey = null
        if (!reordered) syncNowPlayingQueueEntries(entries, sourceEntries)
    }

    private fun roomMove(sourceEntries: List<NowPlayingQueueEntry>): NowPlayingRoomQueueMove? {
        val index = entries.indexOfFirst { it.key == draggedKey }
        val target = entries.getOrNull(index)?.occurrenceId ?: return null
        return when (index) {
            0 -> NowPlayingRoomQueueMove(target, null, "prepend")
            entries.lastIndex -> NowPlayingRoomQueueMove(target, null, "end")
            else -> moveBesideSurvivingNeighbor(target, index, sourceEntries)
        }
    }

    private fun moveBesideSurvivingNeighbor(
        target: String,
        index: Int,
        sourceEntries: List<NowPlayingQueueEntry>
    ): NowPlayingRoomQueueMove {
        val available = sourceEntries.mapNotNullTo(HashSet()) { it.occurrenceId }
        val previous = survivingNeighbor(index - 1 downTo 0, available)
        if (previous != null) return NowPlayingRoomQueueMove(target, previous, "after")
        val next = survivingNeighbor(index + 1 until entries.size, available)
        return if (next != null) NowPlayingRoomQueueMove(target, next, "before")
            else NowPlayingRoomQueueMove(target, null, "prepend")
    }

    private fun survivingNeighbor(indices: IntProgression, available: Set<String>): String? =
        indices.firstNotNullOfOrNull { index -> entries[index].occurrenceId?.takeIf(available::contains) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingQueueSheet(
    displayedQueueItems: List<PlayerQueueDisplayItem>,
    currentIndexInDisplay: Int,
    offlineMode: Boolean,
    allowQueueReorder: Boolean,
    onDismissRequest: () -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val screenScope = rememberCoroutineScope()
    val localPlaylistRepo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val dislikedSongRepo = remember { AppContainer.dislikedSongRepo }
    val dislikedKeys by dislikedSongRepo.dislikedKeysFlow
        .collectAsStateWithLifecycle(initialValue = emptySet())
    val snackbarHostState = remember { SnackbarHostState() }
    val playerPlaylists by PlayerManager.playlistsFlow.collectAsStateWithLifecycle()
    val queueDisplayRevision by PlayerManager.currentQueueDisplayRevisionFlow.collectAsStateWithLifecycle()
    val allLocalPlaylists by localPlaylistRepo.playlists.collectAsStateWithLifecycle(
        initialValue = playerPlaylists
    )
    val displayedQueue = remember(displayedQueueItems) {
        displayedQueueItems.map { it.song }
    }
    val favoriteSongLookup = rememberFavoriteSongLookup(allLocalPlaylists, context)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var showQueueIndexJumpDialog by remember { mutableStateOf(false) }
    var queueIndexInput by remember { mutableStateOf("") }
    val sourceEntries = remember(displayedQueueItems) {
        buildNowPlayingQueueEntriesFromDisplayItems(displayedQueueItems)
    }
    val initialQueueScrollTarget = remember(sourceEntries, currentIndexInDisplay) {
        resolveNowPlayingQueueScrollTarget(
            queueSize = sourceEntries.size,
            currentIndex = currentIndexInDisplay
        )
    }
    val queueListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialQueueScrollTarget ?: 0
    )
    var initialQueuePositioned by remember { mutableStateOf(initialQueueScrollTarget != null) }
    val reorderOwner = remember { NowPlayingQueueReorderOwner(sourceEntries) }
    val queueEntries = reorderOwner.entries
    val queueOrderDirty = reorderOwner.isDirty
    val currentEntryKey = sourceEntries.getOrNull(currentIndexInDisplay)?.key
    val currentIndexInQueueEntries = currentEntryKey
        ?.let { key -> queueEntries.indexOfFirst { it.key == key } }
        ?.takeIf { it >= 0 }
        ?: currentIndexInDisplay
    val latestCurrentEntryKey by rememberUpdatedState(currentEntryKey)
    val latestCurrentIndexInQueueEntries by rememberUpdatedState(currentIndexInQueueEntries)
    val latestQueueReorderEnabled by rememberUpdatedState(
        isNowPlayingQueueReorderEnabled(
            selectionMode = selectionMode,
            allowQueueReorder = allowQueueReorder
        )
    )
    val latestSourceEntries by rememberUpdatedState(sourceEntries)
    val queueItemKeys by remember {
        derivedStateOf {
            queueEntries.mapTo(LinkedHashSet()) { it.key }
        }
    }
    val selectedSongs by remember {
        derivedStateOf {
            queueEntries.filter { it.key in selectedKeys }.map { it.song }
        }
    }
    val allItemsSelected = queueEntries.isNotEmpty() &&
        selectedKeys.size == queueItemKeys.size &&
        selectedKeys.containsAll(queueItemKeys)
    val reorderState = rememberReorderableLazyListState(
        listState = queueListState,
        onMove = { from: ItemPosition, to: ItemPosition ->
            reorderOwner.move(latestQueueReorderEnabled, from.key, to.key)
        },
        onDragEnd = { _, _ ->
            reorderOwner.finish(
                enabled = latestQueueReorderEnabled,
                currentKey = latestCurrentEntryKey,
                currentIndex = latestCurrentIndexInQueueEntries,
                sourceEntries = latestSourceEntries,
                commitRoomMove = { move ->
                    PlayerManager.moveRoomQueueEntry(move.targetId, move.anchorId, move.placement)
                }
            ) { songs, index ->
                PlayerManager.reorderQueue(
                    queue = songs,
                    currentIndexInQueue = index
                )
            }
        },
        maxScrollPerFrame = NowPlayingQueueReorderAutoScrollMaxPerFrame,
        dragCancelledAnimation = SpringDragCancelledAnimation(
            stiffness = QueueReorderDragCancelStiffness
        )
    )

    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    var dismissingQueue by remember { mutableStateOf(false) }

    fun dismissQueue() {
        if (dismissingQueue) return
        dismissingQueue = true
        showExportSheet = false
        showQueueIndexJumpDialog = false
        exitSelection()
        screenScope.launch {
            runCatching { sheetState.hide() }
            onDismissRequest()
        }
    }

    fun scrollToQueueIndex(index: Int) {
        screenScope.scrollToNowPlayingQueueIndex(index, queueEntries.size, reorderState.listState)
    }

    fun locateCurrentQueueItem() {
        scrollToQueueIndex(currentIndexInQueueEntries)
    }

    fun openQueueIndexJumpDialog() {
        context.performHapticFeedback(HapticFeedbackEffect.Click)
        queueIndexInput = (currentIndexInQueueEntries + 1)
            .coerceIn(1, queueEntries.size.coerceAtLeast(1))
            .toString()
        showQueueIndexJumpDialog = true
    }

    fun toggleItem(key: String) {
        selectedKeys = if (key in selectedKeys) {
            selectedKeys - key
        } else {
            selectedKeys + key
        }
    }

    fun applySelection(keys: Set<String>) {
        selectedKeys = keys
        if (keys.isEmpty()) selectionMode = false
    }

    fun toggleQueueSongFavorite(song: SongItem, isFavoriteSong: Boolean) {
        screenScope.launchLocalPlaylistMutation("toggleNowPlayingQueueSongFavorite") {
            if (isFavoriteSong) {
                localPlaylistRepo.removeFromFavorites(song)
            } else {
                localPlaylistRepo.addToFavorites(song)
            }
        }
    }

    fun toggleQueueSongDislike(song: SongItem) {
        val key = HeartbeatSongIdentity.identityKey(song)
        screenScope.launch { dislikedSongRepo.toggle(key, DislikeKind.SONG, song.dislikeDisplay()) }
    }

    LaunchedEffect(sourceEntries, queueDisplayRevision) {
        reorderOwner.sync(sourceEntries)
    }

    LaunchedEffect(allowQueueReorder) {
        if (!allowQueueReorder) reorderOwner.revokeReorder(sourceEntries)
    }

    LaunchedEffect(queueEntries.size, currentIndexInQueueEntries, selectionMode, queueOrderDirty) {
        val command = planNowPlayingQueueScroll(
            queueSize = queueEntries.size,
            currentIndex = currentIndexInQueueEntries,
            selectionMode = selectionMode,
            queueOrderDirty = queueOrderDirty,
            initialPositioned = initialQueuePositioned,
            firstVisibleItemIndex = queueListState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = queueListState.firstVisibleItemScrollOffset
        )
        if (command.marksPositioned) initialQueuePositioned = true
        command.execute(queueListState)
    }

    LaunchedEffect(queueItemKeys, selectedKeys) {
        val cleanedKeys = selectedKeys.intersect(queueItemKeys)
        if (cleanedKeys != selectedKeys) selectedKeys = cleanedKeys
    }

    ModalBottomSheet(
        onDismissRequest = ::dismissQueue,
        sheetState = sheetState,
        sheetGesturesEnabled = false
    ) {
        BackHandler(enabled = selectionMode && !showExportSheet) {
            exitSelection()
        }

        BackHandler(enabled = showExportSheet) {
            showExportSheet = false
        }

        if (showQueueIndexJumpDialog) {
            NowPlayingQueueIndexJumpDialog(
                queueSize = queueEntries.size,
                input = queueIndexInput,
                onInputChange = { queueIndexInput = it },
                onDismiss = { showQueueIndexJumpDialog = false },
                onJump = { targetIndex ->
                    scrollToQueueIndex(targetIndex)
                    showQueueIndexJumpDialog = false
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxHeight(QueueSheetMaxHeightFraction)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column(Modifier.fillMaxSize()) {
                if (selectionMode) {
                    NowPlayingQueueSelectionToolbar(
                        selectedCount = selectedKeys.size,
                        allSelected = allItemsSelected,
                        canExport = selectedSongs.isNotEmpty(),
                        canRemove = selectedSongs.isNotEmpty() && !queueOrderDirty,
                        onSelectAll = {
                            applySelection(selectAllNowPlayingQueueKeys(allItemsSelected, queueItemKeys))
                        },
                        onRemove = { showRemoveConfirm = true },
                        onInvertSelection = {
                            applySelection(invertNowPlayingQueueSelection(
                                queueItemKeys,
                                selectedKeys
                            ))
                        },
                        onExport = { showExportSheet = true },
                        onExitSelection = ::exitSelection
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 18.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(CoreCommonR.string.playlist_queue),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = pluralStringResource(
                                    AppR.plurals.nowplaying_queue_count_format,
                                    displayedQueue.size,
                                    displayedQueue.size
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (currentIndexInQueueEntries >= 0) {
                            val queueIndexButtonShape = neriRoundedShape(999.dp)
                            Surface(
                                modifier = Modifier
                                    .clip(queueIndexButtonShape)
                                    .clickable(onClick = ::openQueueIndexJumpDialog),
                                shape = queueIndexButtonShape,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.76f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(
                                            CoreCommonR.string.nowplaying_queue_current_position,
                                            currentIndexInQueueEntries + 1
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                LazyColumn(
                    state = reorderState.listState,
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (allowQueueReorder) {
                                Modifier.reorderable(reorderState)
                            } else {
                                Modifier
                            }
                        )
                        .bottomSheetScrollGuard(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = 98.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        items = queueEntries,
                        key = { _, entry -> entry.key },
                        contentType = { _, _ -> "queue_song" }
                    ) { index, entry ->
                        ReorderableItem(state = reorderState, key = entry.key) { isDragging ->
                            val isFavoriteSong = remember(favoriteSongLookup, entry.song) {
                                favoriteSongLookup.contains(entry.song)
                            }
                            val isDislikedSong = remember(dislikedKeys, entry.song) {
                                HeartbeatSongIdentity.identityKey(entry.song) in dislikedKeys
                            }
                            val rowScale by animateFloatAsState(
                                targetValue = queueRowScale(isDragging),
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                label = "queue_row_scale"
                            )
                            NowPlayingQueueRow(
                                modifier = Modifier
                                    .graphicsLayer {
                                        scaleX = rowScale
                                        scaleY = rowScale
                                    },
                                index = index,
                                song = entry.song,
                                isCurrent = entry.key == currentEntryKey,
                                isFavoriteSong = isFavoriteSong,
                                isDislikedSong = isDislikedSong,
                                offlineMode = offlineMode,
                                selectionMode = selectionMode,
                                selected = entry.key in selectedKeys,
                                onPlay = {
                                    PlayerManager.playFromQueue(entry.queueIndex)
                                    dismissQueue()
                                },
                                onLongPress = {
                                    selectionMode = true
                                    selectedKeys = selectedKeys + entry.key
                                },
                                onToggleSelect = { toggleItem(entry.key) },
                                onPlayNext = { PlayerManager.addToQueueNext(entry.song) },
                                onAddToEnd = { PlayerManager.addToQueueEnd(entry.song) },
                                onFavoriteToggle = {
                                    toggleQueueSongFavorite(entry.song, isFavoriteSong)
                                },
                                onDislikeToggle = {
                                    toggleQueueSongDislike(entry.song)
                                },
                                onRemoveFromQueue = {
                                    PlayerManager.removeQueueItem(entry.queueIndex)
                                },
                                dragHandle = if (
                                    shouldShowNowPlayingQueueDragHandle(
                                        selectionMode = selectionMode,
                                        allowQueueReorder = allowQueueReorder
                                    )
                                ) {
                                    {
                                        QueueRowReorderHandle(reorderState)
                                    }
                                } else {
                                    null
                                }
                            )
                        }
                    }
                }
            }

            if (!selectionMode) {
                NowPlayingQueueQuickActionsFab(
                    queueSize = displayedQueue.size,
                    currentIndex = currentIndexInQueueEntries,
                    hasSourceRoute = onOpenCurrentPlaybackSource != null,
                    onLocateCurrent = {
                        locateCurrentQueueItem()
                    },
                    onOpenSource = {
                        dismissQueue()
                        onOpenCurrentPlaybackSource?.invoke()
                    },
                    onEnterSelection = {
                        selectionMode = true
                        selectedKeys = emptySet()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 20.dp)
                )
            }

            NeriOverlaySnackbarHost(
                hostState = snackbarHostState,
                applyNavigationBarsPadding = false
            )
        }
    }

    if (showRemoveConfirm) {
        NowPlayingQueueRemoveConfirmDialog(
            selectedCount = selectedKeys.size,
            onDismiss = { showRemoveConfirm = false },
            onConfirm = {
                showRemoveConfirm = false
                removeSelectedNowPlayingQueueEntries(
                    sourceEntries,
                    selectedKeys,
                    PlayerManager::removeQueueItems
                )
                exitSelection()
            }
        )
    }

    if (showExportSheet) {
        PlaylistExportSheet(
            title = stringResource(CoreCommonR.string.playlist_export_to_local),
            playlists = allLocalPlaylists.filterNot {
                LocalFilesPlaylist.isSystemPlaylist(it, context)
            },
            selectedCount = selectedSongs.size,
            onDismissRequest = { showExportSheet = false },
            onCreateAndExport = { name ->
                val songs = selectedSongs
                screenScope.launchLocalPlaylistMutation(
                    operation = "createPlaylistFromNowPlayingQueue",
                    onResult = { result ->
                        screenScope.showPlaylistBatchExportCreatedResult(
                            context = context,
                            snackbarHostState = snackbarHostState,
                            repository = localPlaylistRepo,
                            result = result
                        )
                    }
                ) {
                    localPlaylistRepo.createPlaylistWithSongs(name, songs)
                }
                showExportSheet = false
                dismissQueue()
            },
            onExportToPlaylist = { playlist ->
                val songs = selectedSongs
                screenScope.launchLocalPlaylistMutation(
                    operation = "exportSongsFromNowPlayingQueue",
                    onResult = { result ->
                        screenScope.showPlaylistBatchExportAddedResult(
                            context = context,
                            snackbarHostState = snackbarHostState,
                            repository = localPlaylistRepo,
                            targetPlaylistId = playlist.id,
                            targetPlaylistName = playlist.name,
                            result = result
                        )
                    }
                ) {
                    localPlaylistRepo.addSongsToPlaylistWithResult(playlist.id, songs)
                }
                showExportSheet = false
                dismissQueue()
            }
        )
    }
}
