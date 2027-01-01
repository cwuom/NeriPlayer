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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LowPriority
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.ui.component.download.startMissingSongDownloads
import moe.ouom.neriplayer.ui.component.playback.lan.lanPlaybackControls
import moe.ouom.neriplayer.ui.component.playlist.prepare.SongPrepareSheet
import moe.ouom.neriplayer.ui.component.song.disabledReason
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.lanErrorText
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.screen.playback.shouldConfirmFavoriteSync
import moe.ouom.neriplayer.ui.screen.playlist.playlistDownloadCandidates
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/**
 * 能多选歌曲的页面用它做最外层，代替原来的 Surface 或 Box。选中第一首时托盘升起，全部取消或退出多选时收回
 *
 * [songs] 是选中的歌，按页面上的先后。放进了队列、写进了收藏或歌单、真的开始下载以后才调用 [onDone]，页面在那里退出多选，
 * 没有成功或用户取消时选中的歌都留着。[tools] 是这一页还能对选中的歌做什么。[queue] 返回放进队列的歌曲数，0 表示没有放进去，
 * 要先问用户一句的，问完放进去了再调用 onLater。[favorite] 写完以后一定要说有没有写成，在哪个线程都可以
 */
@Composable
internal fun SelectionTrayHost(
    selecting: Boolean,
    songs: () -> List<SongItem>,
    onDone: () -> Unit,
    tools: SelectionTools,
    modifier: Modifier = Modifier,
    queue: (Context, List<SongItem>, QueueInsertPlacement, onLater: () -> Unit) -> Int = ::queueSelectedSongs,
    favorite: (Context, List<SongItem>, onResult: (Boolean) -> Unit) -> Unit = ::favoriteSelectedSongs,
    prepare: @Composable (SongsToAdd, onDismiss: () -> Unit) -> Unit = { request, onDismiss ->
        SongPrepareSheet(request.songs, onStarted = request.onAdded, onDismissRequest = onDismiss)
    },
    content: @Composable BoxScope.() -> Unit
) {
    val chosen by remember(selecting, songs) { derivedStateOf { if (selecting) songs() else emptyList() } }
    val rise = animateFloatAsState(
        targetValue = if (chosen.isEmpty()) 0f else 1f,
        animationSpec = if (chosen.isEmpty()) NeriMotion.snappy() else NeriMotion.smooth(),
        label = "selection-tray-rise"
    )
    val glass = rememberSelectionTrayBackdrop(rise)
    val size = remember { mutableStateOf(SelectionTrayHeight) }
    val lift = remember(rise) { SelectionTrayLift(rise, size) }
    LocalRaisedSelectionTrays.current.Register(lift)
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val sheets = remember { SelectionToolSheets() }
    val handover = remember { SelectionHandover() }
    handover.chosen = { chosen }
    handover.leave = onDone
    if (chosen.isEmpty()) handover.startOver()

    fun save(songs: List<SongItem>) = handover.save(songs) { onSaved ->
        favorite(context, songs) { saved -> scope.launch { onSaved(saved) } }
    }
    // 本地文件没法同步时先说一声
    fun favoriteOrAsk(songs: List<SongItem>) {
        if (shouldConfirmFavoriteSync(songs, context)) sheets.confirmingFavorite = songs else save(songs)
    }
    fun finishLater(songs: List<SongItem>): () -> Unit {
        val finish = handover.finisher(songs)
        return { scope.launch { finish() } }
    }
    CompositionLocalProvider(LocalSelectionTrayLift provides lift) {
        // 点到页面的空白处时不能落到下面那一页上，这一点与 Surface 相同
        Box(modifier.onPlaced { lift.page = it }.pointerInput(Unit) {}, propagateMinConstraints = true) {
            Box(Modifier.behindSelectionTray(glass), content = content)
            RisingTray(
                chosen, rise, size, lift.column, glass,
                tools = { shown ->
                    trayTools(
                        tools, shown,
                        onFavorite = { handover.offer(::favoriteOrAsk) },
                        onAddToPlaylist = {
                            val choose = tools.onAddToPlaylist ?: { request -> sheets.choosingPlaylist = request }
                            handover.offer { songs -> choose(SongsToAdd(songs, finishLater(songs))) }
                        },
                        onDownload = {
                            val download = tools.onDownload
                                ?: { songs, onStarted -> sheets.showingDownloads = startMissingSongDownloads(context, songs, onStarted) }
                            // 图标收回的途中还能点到，那时选中的已经全是本地文件
                            handover.offer { songs ->
                                playlistDownloadCandidates(songs).takeIf { it.isNotEmpty() }?.let { download(it, finishLater(songs)) }
                            }
                        },
                        onPrepare = { handover.offer { songs -> sheets.preparing = SongsToAdd(songs, finishLater(songs)) } },
                        onPage = { act -> handover.offer { act() } }
                    )
                },
                onQueue = { placement ->
                    handover.offer { songs -> if (queue(context, songs, placement, finishLater(songs)) > 0) handover.finish(songs) }
                }
            )
        }
    }
    sheets.preparing?.let { prepare(it) { sheets.preparing = null } }
    sheets.Show(scope, onPickFavorites = ::favoriteOrAsk, onFavorite = ::save)
}

/** 选中的歌交出去以后，办成了才退出多选 */
private class SelectionHandover {
    var chosen: () -> List<SongItem> = ::emptyList
    var leave: () -> Unit = {}
    private var handled = emptyList<SongItem>()
    private var saving: List<SongItem>? = null
    private var round = 0

    /** 选中的歌清空了，之后再选就是新的一轮 */
    fun startOver() {
        round++
        handled = emptyList()
    }

    /** 点下去的那一刻再看一眼选中的歌：托盘收回的途中还能点到，那时已经没有了，或者还是刚处理过的那批 */
    fun offer(take: (List<SongItem>) -> Unit) {
        val now = chosen()
        if (now.isNotEmpty() && now !== handled) take(now)
    }

    /** [songs] 办成了。等结果的时候用户可能又选了别的歌，那时不能替他退出多选 */
    fun finish(songs: List<SongItem>) {
        val now = chosen()
        val done = songs.mapTo(HashSet()) { it.stableKey() }
        if (now.isEmpty() || now.any { it.stableKey() !in done }) return
        handled = now
        leave()
    }

    /** 给要等结果的操作用。等到的时候已经是新的一轮了，就算选的是同几首歌也不能替用户退出 */
    fun finisher(songs: List<SongItem>): () -> Unit {
        val asked = round
        return { if (round == asked) finish(songs) }
    }

    /** 连点两下爱心时，上一次写完之前不再写同一批 */
    fun save(songs: List<SongItem>, write: (onSaved: (Boolean) -> Unit) -> Unit) {
        if (saving === songs) return
        saving = songs
        val finish = finisher(songs)
        write { done ->
            if (saving === songs) saving = null
            if (done) finish()
        }
    }
}

/** 整页就是一个 Scaffold 时用它，托盘盖在 Scaffold 上面 */
@Composable
internal fun SelectionTrayScaffold(
    selecting: Boolean,
    songs: () -> List<SongItem>,
    onDone: () -> Unit,
    tools: SelectionTools,
    snackbarHost: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    SelectionTrayHost(selecting, songs, onDone, tools) {
        Scaffold(
            contentWindowInsets = NavigationHostPageContentWindowInsets,
            containerColor = Color.Transparent,
            snackbarHost = snackbarHost,
            topBar = topBar,
            content = content
        )
    }
}

/** 常用的在前：每个页面都有的排在一起，位置不随页面变；只有歌单里才有的靠后，删除放最后 */
private fun trayTools(
    page: SelectionTools,
    songs: List<SongItem>,
    onFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onPrepare: () -> Unit,
    onPage: (() -> Unit) -> Unit
): List<SelectionTool> = buildList {
    add(SelectionTool(Icons.AutoMirrored.Rounded.PlaylistAdd, CoreCommonR.string.playlist_add_to, onClick = onAddToPlaylist))
    if (page.canDownload) {
        val downloadable = songs.any { !it.isLocalSong() }
        add(SelectionTool(Icons.Rounded.Download, CoreCommonR.string.cd_download_selected, downloadable, !page.busy, onDownload))
    }
    if (page.canFavorite) add(SelectionTool(Icons.Rounded.FavoriteBorder, CoreCommonR.string.favorite_add, onClick = onFavorite))
    add(SelectionTool(Icons.Rounded.AutoFixHigh, CoreCommonR.string.song_prepare_title, onClick = onPrepare))
    page.onMove?.let {
        add(SelectionTool(Icons.Rounded.LowPriority, R.string.playlist_insert_action, enabled = it.enabled && !page.busy) { onPage(it.onClick) })
    }
    page.onSync?.let {
        add(SelectionTool(Icons.Rounded.Sync, CoreCommonR.string.local_playlist_sync_netease_playlist, enabled = it.enabled) { onPage(it.onClick) })
    }
    page.removal?.let { add(SelectionTool(it.icon, it.label, enabled = it.enabled && !page.busy) { onPage(it.onRemove) }) }
}

@Composable
private fun BoxScope.RisingTray(
    chosen: List<SongItem>,
    rise: State<Float>,
    size: MutableState<Dp>,
    column: SelectionTrayColumn,
    glass: AdvancedGlassBackdrop?,
    tools: (List<SongItem>) -> List<SelectionTool>,
    onQueue: (QueueInsertPlacement) -> Unit
) {
    val risen by remember(rise) { derivedStateOf { rise.value > 0f } }
    val last = remember { LastSelection() }
    // 收回以后不再拿着刚才那一批
    if (chosen.isNotEmpty() || !risen) last.songs = chosen
    if (last.songs.isEmpty()) return
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .align(Alignment.BottomCenter)
            .absolutePadding(left = with(density) { column.left.toDp() }, right = with(density) { column.right.toDp() })
            .padding(bottom = LocalMiniPlayerHeight.current + SelectionTrayGap),
        contentAlignment = Alignment.BottomCenter
    ) {
        SelectionQueueTray(
            songs = last.songs,
            rise = rise,
            available = maxWidth,
            onQueue = onQueue,
            tools = tools(last.songs),
            short = LocalConfiguration.current.screenHeightDp < SHORT_WINDOW_DP,
            size = size,
            glass = glass
        )
    }
}

/** 比这还矮的窗口里托盘只排一排，平放的手机都算 */
private const val SHORT_WINDOW_DP = 480

/** 收回的途中托盘上还是刚才那几张封面 */
private class LastSelection {
    var songs = emptyList<SongItem>()
}

internal fun queueSelectedSongs(context: Context, songs: List<SongItem>, placement: QueueInsertPlacement, onLater: () -> Unit): Int =
    queueSelectedSongs(context, songs, placement, onLater) { AppFeedback.show(context, it) }

/** 从弹出的面板里放歌时用它，应用的提示条在面板后面，看不见 */
internal fun queueSelectedSongsFromSheet(context: Context, songs: List<SongItem>, placement: QueueInsertPlacement, onLater: () -> Unit): Int =
    queueSelectedSongs(context, songs, placement, onLater) { AppFeedback.show(context, it, preferSnackbar = false) }

private fun queueSelectedSongs(
    context: Context,
    songs: List<SongItem>,
    placement: QueueInsertPlacement,
    onLater: () -> Unit,
    show: (String) -> Unit
): Int {
    val resources = context.resources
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
    fun tell(result: QueueBatchResult) = queueBatchMessage(resources, result, placement)?.let(show)
    val later = { result: QueueBatchResult -> tell(result); onLater() }
    fun add(): Int {
        val playing = PlayerManager.currentSongFlow.value
        val next = placement == QueueInsertPlacement.NEXT
        val result = if (next) PlayerManager.addToQueueNext(playable, later) else PlayerManager.addToQueueEnd(playable, later)
        tell(result.withoutPlaying(playable, playing))
        return result.queued
    }
    if (!AppContainer.isInitialized() || (PlayerManager.initialized && !selectionQueueWait.busy)) return add()
    selectionQueueWait.start(
        context, request = songs to placement, onFailed = { show(resources.getString(CoreCommonR.string.server_action_failed)) }
    ) { if (add() > 0) onLater() }
    return 0
}

/** 正在播放的那首留在原处，不会再放一遍，说放了几首时不算它 */
internal fun QueueBatchResult.withoutPlaying(songs: List<SongItem>, playing: SongItem?): QueueBatchResult =
    if (queued > 0 && playing != null && songs.any { it.sameIdentityAs(playing) }) copy(queued = queued - 1) else this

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
