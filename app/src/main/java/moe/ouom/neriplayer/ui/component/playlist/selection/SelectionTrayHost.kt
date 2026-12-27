package moe.ouom.neriplayer.ui.component.playlist.selection

import android.content.Context
import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.ui.component.playback.lan.lanPlaybackControls
import moe.ouom.neriplayer.ui.component.song.disabledReason
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.lanErrorText
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 能多选歌曲的页面用它做最外层，代替原来的 Surface 或 Box。选中第一首时托盘升起，全部取消或退出多选时收回
 *
 * [songs] 是选中的歌，按页面上的先后；放进队列以后调用 [onQueued]，页面在那里退出多选。
 * [queue] 返回放进队列的歌曲数，0 表示没有放进去，这时选中的歌留着
 */
@Composable
internal fun SelectionTrayHost(
    selecting: Boolean,
    songs: () -> List<SongItem>,
    onQueued: () -> Unit,
    modifier: Modifier = Modifier,
    queue: (Context, List<SongItem>, QueueInsertPlacement) -> Int = ::queueSelectedSongs,
    content: @Composable BoxScope.() -> Unit
) {
    val chosen by remember(selecting, songs) { derivedStateOf { if (selecting) songs() else emptyList() } }
    val rise = animateFloatAsState(
        targetValue = if (chosen.isEmpty()) 0f else 1f,
        animationSpec = if (chosen.isEmpty()) NeriMotion.snappy() else NeriMotion.smooth(),
        label = "selection-tray-rise"
    )
    val lift = remember(rise) { SelectionTrayLift(rise) }
    LocalRaisedSelectionTrays.current.Register(rise)
    val sent = remember { LastSelection() }
    CompositionLocalProvider(LocalSelectionTrayLift provides lift) {
        // 点到页面的空白处时不能落到下面那一页上，这一点与 Surface 相同
        Box(modifier.onPlaced { lift.page = it }.pointerInput(Unit) {}) {
            content()
            RisingTray(chosen, rise, lift.column) { context, placement ->
                // 点下去的那一刻再看一眼选中的歌：托盘收回的途中还能点到，那时已经没有了，或者还是刚放进去的那批
                val now = chosen
                if (now.isNotEmpty() && now !== sent.songs && queue(context, now, placement) > 0) {
                    sent.songs = now
                    onQueued()
                }
            }
        }
    }
}

/** 整页就是一个 Scaffold 时用它，托盘盖在 Scaffold 上面 */
@Composable
internal fun SelectionTrayScaffold(
    selecting: Boolean,
    songs: () -> List<SongItem>,
    onQueued: () -> Unit,
    snackbarHost: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    SelectionTrayHost(selecting, songs, onQueued) {
        Scaffold(
            contentWindowInsets = NavigationHostPageContentWindowInsets,
            containerColor = Color.Transparent,
            snackbarHost = snackbarHost,
            topBar = topBar,
            content = content
        )
    }
}

@Composable
private fun BoxScope.RisingTray(
    chosen: List<SongItem>,
    rise: State<Float>,
    column: SelectionTrayColumn,
    onQueue: (Context, QueueInsertPlacement) -> Unit
) {
    val risen by remember(rise) { derivedStateOf { rise.value > 0f } }
    val last = remember { LastSelection() }
    if (chosen.isNotEmpty()) last.songs = chosen
    if (last.songs.isEmpty() || (chosen.isEmpty() && !risen)) return
    val context = LocalContext.current
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .align(Alignment.BottomCenter)
            .absolutePadding(left = with(density) { column.left.toDp() }, right = with(density) { column.right.toDp() })
            .padding(bottom = LocalMiniPlayerHeight.current + SelectionTrayGap)
    ) {
        SelectionQueueTray(
            songs = last.songs,
            rise = rise,
            available = maxWidth,
            onQueue = { placement -> onQueue(context, placement) }
        )
    }
}

/** 收回的途中托盘上还是刚才那几张封面，刚放进队列的那批也要记着 */
private class LastSelection {
    var songs = emptyList<SongItem>()
}

internal fun queueSelectedSongs(context: Context, songs: List<SongItem>, placement: QueueInsertPlacement): Int =
    queueSelectedSongs(songs, placement, context.resources) { AppFeedback.show(context, it) }

/** 从弹出的面板里放歌时用它，应用的提示条在面板后面，看不见 */
internal fun queueSelectedSongsFromSheet(context: Context, songs: List<SongItem>, placement: QueueInsertPlacement): Int =
    queueSelectedSongs(songs, placement, context.resources) { AppFeedback.show(context, it, preferSnackbar = false) }

private fun queueSelectedSongs(
    songs: List<SongItem>,
    placement: QueueInsertPlacement,
    resources: Resources,
    show: (String) -> Unit
): Int {
    // 模组标明放不了的歌不进队列，不然放到它时会停下来，与播放全部一致
    val playable = songs.filter { it.disabledReason == null }
    val problem = when {
        !mayEditRoomQueue() -> resources.getString(lanErrorText("DENIED"))
        playable.isEmpty() -> songs.firstNotNullOfOrNull { it.disabledReason }
        else -> null
    }
    if (problem != null) {
        show(problem)
        return 0
    }
    val next = placement == QueueInsertPlacement.NEXT
    val result = if (next) PlayerManager.addToQueueNext(playable) else PlayerManager.addToQueueEnd(playable)
    queueBatchMessage(resources, result, placement)?.let(show)
    return result.queued
}

/** 放进去了几首，有几首房间没收。两样都没有时返回 null，那时播放器已经自己说明了原因 */
internal fun queueBatchMessage(resources: Resources, result: QueueBatchResult, placement: QueueInsertPlacement): String? {
    val done = if (placement == QueueInsertPlacement.NEXT) R.plurals.selection_queue_next_done else R.plurals.selection_queue_end_done
    return listOf(done to result.queued, R.plurals.selection_queue_refused to result.refusedByRoom)
        .filter { (_, count) -> count > 0 }
        .joinToString("\n") { (message, count) -> resources.getQuantityString(message, count, count) }
        .ifEmpty { null }
}

/** 局域网房间里没有切歌权限的成员改不了队列，主控会逐首拒绝，所以先看一眼 */
private fun mayEditRoomQueue(): Boolean =
    !AppContainer.isInitialized() || lanPlaybackControls(AppContainer.lanListenTogether.state.value).seek
