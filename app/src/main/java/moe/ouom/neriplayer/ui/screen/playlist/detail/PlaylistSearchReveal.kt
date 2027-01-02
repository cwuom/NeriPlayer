package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernDockedSearchSlotHeight
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistDockedSearchRevealProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistEasedProgress
import moe.ouom.neriplayer.ui.screen.playlist.shouldShowPlaylistSearch
import moe.ouom.neriplayer.ui.theme.NeriMotion
import kotlin.time.Duration.Companion.milliseconds

/** 临界阻尼：一开始就走得快，收尾慢慢停住，歌曲列表跟着下移时不会来回晃 */
private const val PlaylistSearchStiffness = 900f
private const val SearchComposedThreshold = 0.001f
private const val DockHandoverProgress = 0.5f

/** 键盘等展开走完大半再升起，两段动画不抢同一批帧 */
private val PlaylistSearchKeyboardDelay = 120.milliseconds
private const val SearchFocusAttempts = 60

/**
 * 歌单搜索框的展开进度，以及它待在头部还是吸在顶栏下面
 *
 * 进度每一帧都变，只在布局和绘制阶段读取，展开时整页和歌曲列表不跟着逐帧重组
 */
@Stable
internal class PlaylistSearchReveal(
    private val listState: LazyListState,
    private val progress: State<Float>,
    private val input: State<TextFieldValue>,
    private val dockDistancePx: Int,
    private val canDock: Boolean
) {
    /** 这次打开后在头部露过面。没有输入内容时它随头部滚走，不再从顶栏下面冒出来 */
    private var shownInHeader by mutableStateOf(false)
    private var scrollingToHeader by mutableStateOf(false)

    /** 焦点该在头部还是顶栏下面的输入框，由 [watchFocusPlace] 更新 */
    var focusInHeader by mutableStateOf(true)
        private set

    private var dockedHeld by mutableStateOf(false)

    private val scrolledDockProgress: Float
        get() = if (!canDock) 0f else resolvePlaylistDockedSearchRevealProgress(
            listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, dockDistancePx
        )

    private val dockProgress: Float
        get() = if (visibility <= 0f || (shownInHeader && input.value.text.isBlank())) 0f else scrolledDockProgress

    val visibility: Float get() = progress.value.coerceIn(0f, 1f)
    val dockedVisualProgress: Float get() = resolvePlaylistEasedProgress(dockProgress)
    val dockedSlotProgress: Float get() = visibility * dockedVisualProgress

    /** 收起动画走完之前输入框还留在页面上 */
    val composed: Boolean by derivedStateOf { visibility > SearchComposedThreshold }

    /** 焦点交回头部之前，顶栏下面的输入框缩到 0 高也要留着，先拆掉键盘会跟着收起 */
    val holdDocked: Boolean get() = dockedHeld && composed

    /** 头部只露出一截或已经滚走、顶栏下面又还没有搜索框时，先滚回头部，否则点开了也看不见 */
    suspend fun open(): Boolean {
        shownInHeader = false
        val scrolled = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        if (!canDock || !scrolled || scrolledDockProgress >= 1f) return false
        scrollingToHeader = true
        try {
            listState.animateScrollToItem(0)
        } finally {
            scrollingToHeader = false
        }
        return true
    }

    /** 两个输入框都没露出来的那一段，焦点留在原处 */
    suspend fun watchFocusPlace() {
        snapshotFlow {
            when {
                !canDock || visibility <= 0f || scrollingToHeader || listState.firstVisibleItemIndex == 0 -> true
                dockProgress >= DockHandoverProgress -> false
                else -> focusInHeader
            }
        }.collect { focusInHeader = it }
    }

    fun onFocusSettled() {
        dockedHeld = !focusInHeader
    }

    /** 没有输入内容的搜索框随头部滚走时调用 [onLeft] */
    suspend fun watchHeader(onLeft: () -> Unit) {
        if (!canDock) return
        snapshotFlow { listState.firstVisibleItemIndex == 0 }.collect { headerVisible ->
            when {
                headerVisible -> shownInHeader = true
                !shownInHeader -> Unit
                input.value.text.isBlank() -> onLeft()
                else -> shownInHeader = false
            }
        }
    }
}

@Composable
internal fun rememberPlaylistSearchReveal(
    listState: LazyListState,
    searchVisible: Boolean,
    input: State<TextFieldValue>,
    twoPane: Boolean
): PlaylistSearchReveal {
    val progress = animateFloatAsState(
        targetValue = if (searchVisible) 1f else 0f,
        animationSpec = NeriMotion.spring(stiffness = PlaylistSearchStiffness),
        label = "playlist-search"
    )
    val dockDistancePx = with(LocalDensity.current) { PlaylistModernDockedSearchSlotHeight.roundToPx() }
    // 横屏平板两栏时搜索框固定在侧栏，不跟随列表滚动
    return remember(listState, progress, input, dockDistancePx, twoPane) {
        PlaylistSearchReveal(listState, progress, input, dockDistancePx, canDock = !twoPane)
    }
}

/**
 * 搜索框的焦点和键盘
 *
 * 只有用户点开搜索才主动弹键盘；滚动让搜索框换位置时，键盘还开着才把焦点接过去
 *
 * @param inputFocused 头部或顶栏下的搜索框当前是否持有焦点
 * @param onClose 没有输入内容的搜索框被滚走，页面应当收起搜索
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistSearchFocusEffects(
    reveal: PlaylistSearchReveal,
    showSearch: Boolean,
    selectionMode: Boolean,
    autoShowKeyboard: Boolean,
    inputFocused: () -> Boolean,
    focusRequester: FocusRequester,
    onClose: () -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val keyboardVisible by rememberUpdatedState(WindowInsets.isImeVisible)
    val autoKeyboard by rememberUpdatedState(autoShowKeyboard)
    val searching by rememberUpdatedState(shouldShowPlaylistSearch(showSearch, selectionMode))
    val currentInputFocused by rememberUpdatedState(inputFocused)
    val currentOnClose by rememberUpdatedState(onClose)
    // 从下一级返回时搜索可能本来就开着，那不算用户点开
    val seenOpen = remember { mutableStateOf(showSearch) }
    LaunchedEffect(showSearch) {
        val opened = showSearch && !seenOpen.value
        seenOpen.value = showSearch
        if (!opened) return@LaunchedEffect
        val scrolledToHeader = reveal.open()
        if (!autoKeyboard) return@LaunchedEffect
        if (!scrolledToHeader) delay(PlaylistSearchKeyboardDelay)
        // 页面卡顿时输入框会比等待时间更晚放好，逐帧重试到它拿到焦点；期间用户可能已经进了多选
        repeat(SearchFocusAttempts) {
            if (!searching) return@LaunchedEffect
            if (currentInputFocused()) {
                keyboard?.show()
                return@LaunchedEffect
            }
            focusRequester.requestFocus()
            withFrameNanos { }
        }
    }
    LaunchedEffect(reveal, showSearch, selectionMode) {
        if (!shouldShowPlaylistSearch(showSearch, selectionMode)) return@LaunchedEffect
        reveal.watchHeader {
            focusManager.clearFocus()
            keyboard?.hide()
            currentOnClose()
        }
    }
    LaunchedEffect(reveal) { reveal.watchFocusPlace() }
    LaunchedEffect(reveal, reveal.focusInHeader) {
        // 键盘已经收起时再请求焦点，系统会把它重新弹出来
        if (searching && currentInputFocused() && keyboardVisible) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
        reveal.onFocusSettled()
    }
}
