package moe.ouom.neriplayer.ui.screen.local

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistSortAction
import moe.ouom.neriplayer.ui.screen.playlist.insert.PlaylistInsertDialog
import moe.ouom.neriplayer.ui.screen.playlist.reorder.LocalPlaylistReorderState
import moe.ouom.neriplayer.ui.screen.playlist.reorder.LocalPlaylistReorderableItem
import moe.ouom.neriplayer.ui.screen.playlist.reorder.rememberLocalPlaylistReorderState
import moe.ouom.neriplayer.ui.screen.playlist.sort.LocalPlaylistSortSheet
import moe.ouom.neriplayer.ui.screen.playlist.sort.PlaylistSortablePlaybackBar
import moe.ouom.neriplayer.ui.screen.playlist.sort.labelRes
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

/** 一个页面的排序、拖动和相关弹窗；[sort] 为 null 时没有歌可排，只按原样显示 */
internal class LocalCollectionOrdering(
    val collection: LocalSongCollection,
    val sort: LocalCollectionSort?,
    val editor: LocalCollectionOrderEditor,
    val reorderState: LocalPlaylistReorderState,
    val snackbar: SnackbarHostState,
    showSortSheet: MutableState<Boolean>,
    showInsertDialog: MutableState<Boolean>
) {
    var showSortSheet by showSortSheet
    var showInsertDialog by showInsertDialog
    val canReorder: Boolean get() = sort?.canReorder == true
    val listState: LazyListState get() = reorderState.listState
}

@Composable
internal fun rememberLocalCollectionOrdering(
    source: LocalSongCollection,
    playlists: List<LocalPlaylist>,
    snackbar: SnackbarHostState
): LocalCollectionOrdering {
    val editor = rememberLocalCollectionOrderEditor(source.sort?.key, snackbar)
    val sort = rememberLocalCollectionSort(source, playlists, editor)
    val collection = sort?.collection ?: source
    val reorderState = rememberLocalPlaylistReorderState(
        onMove = { from, to -> editor.move(from.key, to.key) },
        canDragOver = { target, _ -> editor.canDragOver(target.key) },
        onDragEnd = { _, _ -> editor.endDrag() }
    )
    SideEffect {
        reorderState.updatePresentedOrder { key -> collection.rowOf(key as? String) + COLLECTION_LEADING_ITEMS }
    }
    return LocalCollectionOrdering(
        collection, sort, editor, reorderState, snackbar,
        showSortSheet = remember(source.key) { mutableStateOf(false) },
        showInsertDialog = remember(source.key) { mutableStateOf(false) }
    )
}

/** 有歌可排的页面才带排序入口 */
@Composable
internal fun LocalCollectionPlaybackBar(
    ordering: LocalCollectionOrdering,
    playbackActions: @Composable (PlaylistSortAction?) -> Unit
) {
    val sort = ordering.sort
    if (sort == null) {
        playbackActions(null)
        return
    }
    PlaylistSortablePlaybackBar(
        order = sort.binding.order,
        defaultOrder = sort.profile.default,
        onOpenSheet = { ordering.showSortSheet = true },
        onReset = { sort.binding.onOrderChange(sort.profile.default) },
        resetDescription = stringResource(AppR.string.local_library_sort_reset),
        playbackActions = playbackActions
    )
}

/** 当前排序下多选没有拖动手柄，进入多选时说明原因 */
@Composable
internal fun LocalCollectionReorderNotice(selectionMode: Boolean, ordering: LocalCollectionOrdering) {
    val resources = LocalResources.current
    LaunchedEffect(selectionMode) {
        val sort = ordering.sort
        if (!selectionMode || sort == null || sort.canReorder) return@LaunchedEffect
        val field = resources.getString(sort.binding.order.field.labelRes())
        ordering.snackbar.showNeriSnackbar(resources.getString(AppR.string.playlist_sort_reorder_disabled, field))
    }
}

/** 拖动时把整行稍微放大，和歌单里的效果一致 */
@Composable
internal fun LazyItemScope.LocalCollectionReorderableRow(
    ordering: LocalCollectionOrdering,
    key: String,
    animatePlacement: Boolean,
    row: @Composable (isDragging: Boolean, modifier: Modifier) -> Unit
) {
    LocalPlaylistReorderableItem(ordering.reorderState, key, animatePlacement = animatePlacement) { isDragging ->
        val scale by animateFloatAsState(
            targetValue = if (isDragging) 1.02f else 1f,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "row-scale"
        )
        row(isDragging, Modifier.graphicsLayer { scaleX = scale; scaleY = scale })
    }
}

@Composable
internal fun LocalCollectionOrderDialogs(
    ordering: LocalCollectionOrdering,
    selectedKeys: Set<String>,
    canInsert: Boolean,
    offlineMode: Boolean
) {
    val scope = rememberCoroutineScope()
    val sort = ordering.sort ?: return
    if (ordering.showSortSheet) {
        LocalPlaylistSortSheet(
            sort = sort.binding,
            songs = sort.customSongs,
            canOrganize = sort.binding.canOrganize,
            onDismissRequest = { ordering.showSortSheet = false },
            songInfoFields = sort.profile.fields
        )
    }
    if (!ordering.showInsertDialog || !canInsert) return
    val collection = ordering.collection
    PlaylistInsertDialog(
        songs = collection.listedSongs,
        selectedKeys = selectedKeys,
        offlineMode = offlineMode,
        onDismiss = { ordering.showInsertDialog = false },
        onConfirm = { preview ->
            ordering.showInsertDialog = false
            if (ordering.editor.insert(preview, selectedKeys)) {
                val firstSongRow = collection.rowOf(collection.listedSongs.first().stableKey())
                scope.launch {
                    ordering.listState.animateScrollToItem(COLLECTION_LEADING_ITEMS + firstSongRow + preview.startPosition - 1)
                }
            }
        }
    )
}
