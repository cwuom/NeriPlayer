package moe.ouom.neriplayer.ui.tv.shell

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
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
import androidx.compose.runtime.snapshotFlow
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.tv.component.LocalTvFocusMemory
import moe.ouom.neriplayer.ui.tv.component.LocalTvKeySounds
import moe.ouom.neriplayer.ui.tv.component.TvBackHandler
import moe.ouom.neriplayer.ui.tv.component.movesFocus

/** 返回键：先退回上一级，再回到导航栏，再回首页，最后才离开应用 */
@Composable
internal fun TvShellBackHandlers(navigator: TvNavigator, entry: TvPageEntry, barFocused: Boolean, toBar: () -> Boolean) {
    TvBackHandler(enabled = !navigator.canGoBack && barFocused && navigator.section != TvSection.Home) {
        entry.stayInBar()
        navigator.select(TvSection.Home)
    }
    TvBackHandler(enabled = !navigator.canGoBack && !barFocused) {
        entry.stayInBar()
        toBar()
    }
    TvBackHandler(enabled = navigator.canGoBack) {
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
        val hold = remember { TvFocusHold() }
        // 点进来的页面空着时留在原地等，栏目的首页空着时才退到导航栏
        val enter = suspend { entry.run(memory, requester, bar, hold::take.takeIf { navigator.canGoBack }) }
        val alpha = remember { Animatable(0f) }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { alpha.animateTo(1f, tween(PageFadeMillis)) }
        LaunchedEffect(entries) { if (keys() && !entry.inBar) enter() }
        var seated by remember { mutableStateOf(false) }
        LaunchedEffect(focused) {
            if (focused) seated = true
            else if (seated && keys() && entry.lostByItself(covered)) enter()
        }
        CompositionLocalProvider(LocalTvFocusMemory provides memory) {
            Box(modifier.fillMaxSize()) {
                TvFocusHolder(hold, requester, covered)
                Box(
                    Modifier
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
}

/**
 * 点进来的页面还没有东西能选时，由它占着焦点，内容一到就交出去
 *
 * 不占住的话系统会把焦点丢给导航栏的第一项，看着就像自己跳回了首页；
 * 等得不耐烦按了左右键，也会真的走到别的栏目去
 */
@Stable
private class TvFocusHold {
    val requester = FocusRequester()

    /** 只在用得着的时候放进页面，平时用方向键不会走到它上面 */
    var wanted by mutableStateOf(false)

    suspend fun take() {
        wanted = true
        requester.requestWhenLaidOut()
    }
}

@Composable
private fun TvFocusHolder(hold: TvFocusHold, content: FocusRequester, covered: () -> Boolean) {
    if (!hold.wanted) return
    val sounds = LocalTvKeySounds.current
    var holding by remember { mutableStateOf(false) }
    LaunchedEffect(holding) {
        if (!holding) {
            // 播放页或面板盖上来时焦点在它们那边。收起来以后系统会先把焦点放到别处，等它放好再接着占
            snapshotFlow(covered).first { !it }
            repeat(LostFocusFrames) { withFrameNanos { } }
            sounds?.onJump()
            hold.requester.requestWhenLaidOut()
        }
        while (holding) {
            sounds?.onJump()
            if (content.requestWhenLaidOut(frames = 1)) break
            delay(EntryRetryMillis)
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(hold.requester)
            .onFocusChanged {
                if (holding && !it.isFocused && !covered()) hold.wanted = false
                holding = it.isFocused
            }
            .focusable()
    )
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
internal class TvPageEntry(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var active = false

    /** 用户自己走到导航栏的，不要再把焦点拉回内容 */
    var inBar = false
        private set
    private var barFocused = false
    private var movedAt = NEVER

    /** 导航栏上的焦点是用户移过去的。页面里的控件消失时，系统会把焦点丢到导航栏第一项，那不算 */
    var barByUser = false
        private set

    /** 焦点在页面和导航栏之外，比如车机一直显示着的播放器 */
    var outside = false

    fun onBarFocus(focused: Boolean) {
        if (focused && !barFocused) barByUser = now() - movedAt < MoveWindowMillis
        barFocused = focused
    }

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

    /** [hold] 不为空时，内容没到就由它占着焦点，等多久都行 */
    suspend fun run(memory: TvFocusMemory, content: FocusRequester, bar: FocusRequester, hold: (suspend () -> Unit)?) {
        active = true
        if (memory.hasTarget) {
            repeat(RestoreWaitFrames) {
                withFrameNanos { }
                if (!memory.hasTarget) return
            }
            memory.forget()
        }
        if (hold != null) return hold()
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
        if (event.key.movesFocus) {
            movedAt = now()
            if (barFocused) barByUser = true
        }
        inBar = when (event.key) {
            Key.DirectionUp -> true
            Key.DirectionDown, Key.DirectionCenter, Key.Enter -> false
            else -> barFocused
        }
        return false
    }

    private companion object {
        /** 按下方向键后，焦点最晚这么久以内会动 */
        const val MoveWindowMillis = 300L
        const val NEVER = Long.MIN_VALUE / 2
    }
}
