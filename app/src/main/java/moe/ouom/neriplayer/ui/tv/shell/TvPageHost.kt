package moe.ouom.neriplayer.ui.tv.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.tv.component.LocalTvFocusMemory

/** 返回键：先退回上一级，再回到导航栏，再回首页，最后才离开应用 */
@Composable
internal fun TvShellBackHandlers(navigator: TvNavigator, entry: TvPageEntry, barFocused: Boolean, toBar: () -> Boolean) {
    BackHandler(enabled = !navigator.canGoBack && barFocused && navigator.section != TvSection.Home) {
        entry.stayInBar()
        navigator.select(TvSection.Home)
    }
    BackHandler(enabled = !navigator.canGoBack && !barFocused) {
        entry.stayInBar()
        toBar()
    }
    BackHandler(enabled = navigator.canGoBack) {
        entry.intoPage()
        navigator.back()
    }
}

@Composable
internal fun TvPageHost(
    navigator: TvNavigator,
    bar: FocusRequester,
    entry: TvPageEntry,
    entries: Int,
    covered: () -> Boolean,
    modifier: Modifier,
    states: TvPageStates = rememberTvPageStates(),
    content: @Composable (TvPage) -> Unit
) {
    val page = navigator.page
    val input = LocalInputModeManager.current
    // 手指操作时控件不接焦点，不用去找
    val keys = { input.inputMode == InputMode.Keyboard }
    LaunchedEffect(page.key, navigator.depth) { states.forgetLeft(navigator) }
    key(page.key) {
        val memory = remember { navigator.memoryOf(page) }
        val requester = remember { FocusRequester() }
        val alpha = remember { Animatable(0f) }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { alpha.animateTo(1f, tween(PageFadeMillis)) }
        LaunchedEffect(entries) { if (keys() && !entry.inBar) entry.run(memory, requester, bar) }
        var seated by remember { mutableStateOf(false) }
        LaunchedEffect(focused) {
            if (focused) seated = true
            else if (seated && keys() && entry.lostByItself(covered)) entry.run(memory, requester, bar)
        }
        CompositionLocalProvider(LocalTvFocusMemory provides memory) {
            Box(
                modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = alpha.value }
                    .onFocusChanged { focused = it.hasFocus }
                    .focusRequester(requester)
                    .focusGroup()
            ) {
                states.holder.SaveableStateProvider(page.key) { content(page) }
            }
        }
    }
}

/** 各页的滚动位置和填过的内容。离开了的详情页不再保留，下次打开从头看起 */
@Stable
internal class TvPageStates(val holder: SaveableStateHolder) {
    private var keys = emptyList<String>()

    fun forgetLeft(navigator: TvNavigator) {
        val now = navigator.pageKeys
        keys.filterNot(now::contains).forEach(holder::removeState)
        keys = now
    }
}

@Composable
internal fun rememberTvPageStates(): TvPageStates {
    val holder = rememberSaveableStateHolder()
    return remember(holder) { TvPageStates(holder) }
}

private const val EntryWaitMillis = 6_000L
private const val EntryRetryMillis = 90L
private const val RestoreWaitFrames = 24
private const val LostFocusFrames = 3

/**
 * 进入一页时把焦点放好
 *
 * 返回时交给原来那一项自己恢复；新页面等内容出来再停到第一项，
 * 内容还没到时先停在导航栏，用户自己动了方向键就不再抢
 */
@Stable
internal class TvPageEntry {
    private var active = false

    /** 用户自己走到导航栏的，不要再把焦点拉回内容 */
    var inBar = false
        private set
    var barFocused = false

    /** 焦点在页面和导航栏之外，比如车机一直显示着的播放器 */
    var outside = false

    fun stayInBar() {
        active = false
        inBar = true
    }

    fun intoPage() {
        inBar = false
    }

    /** 拿着焦点的控件自己消失了（比如重试按钮变成加载中），系统会把焦点丢到导航栏 */
    suspend fun lostByItself(covered: () -> Boolean): Boolean {
        repeat(LostFocusFrames) { withFrameNanos { } }
        return !inBar && !outside && !covered()
    }

    suspend fun run(memory: TvFocusMemory, content: FocusRequester, bar: FocusRequester) {
        active = true
        if (memory.hasTarget) {
            repeat(RestoreWaitFrames) {
                withFrameNanos { }
                if (!memory.hasTarget) return
            }
            memory.forget()
        }
        if (content.requestWhenLaidOut()) return
        bar.requestWhenLaidOut()
        withTimeoutOrNull(EntryWaitMillis) {
            while (active) {
                delay(EntryRetryMillis)
                if (active && content.requestWhenLaidOut(frames = 1)) return@withTimeoutOrNull
            }
        }
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        active = false
        inBar = when (event.key) {
            Key.DirectionUp -> true
            Key.DirectionDown, Key.DirectionCenter, Key.Enter -> false
            else -> barFocused
        }
        return false
    }
}
