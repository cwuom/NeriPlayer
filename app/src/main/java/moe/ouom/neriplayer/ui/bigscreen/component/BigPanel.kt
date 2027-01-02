package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import moe.ouom.neriplayer.ui.component.focus.focusTrap
import moe.ouom.neriplayer.ui.component.focus.OnKeysReturn
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 从右边滑出的面板，一次只有一个 */
@Stable
internal class BigPanelState {
    var content by mutableStateOf<BigPanelContent?>(null)
        private set

    fun show(title: String, subtitle: String? = null, body: @Composable ColumnScope.() -> Unit) {
        content = BigPanelContent(title, subtitle, body)
    }

    fun close() {
        content = null
    }
}

@Stable
internal class BigPanelContent(val title: String, val subtitle: String?, val body: @Composable ColumnScope.() -> Unit)

/**
 * 可能被面板或播放页挡住的一层
 *
 * 挡住时先结束输入，方向键进不来；露出来时焦点回到原来那一项
 */
@Composable
internal fun BigFocusLayer(covered: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val requester = remember { FocusRequester() }
    val outer = LocalBigFocusTrail.current
    val trail = remember(outer) { BigFocusTrail(outer) }
    val keyboard = LocalBigKeyboard.current
    var wasCovered by remember { mutableStateOf(false) }
    DisposableEffect(covered) {
        if (covered) keyboard.finishInput()
        onDispose { }
    }
    LaunchedEffect(covered) {
        if (covered) {
            wasCovered = true
            trail.hold()
        } else if (wasCovered) {
            wasCovered = false
            if (!trail.returnFocus()) requester.requestWhenLaidOut()
        }
    }
    CompositionLocalProvider(LocalBigFocusTrail provides trail) {
        Box(
            modifier = modifier
                .focusRequester(requester)
                .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
                .focusGroup(),
            content = content
        )
    }
}

/** 盖在 [content] 上的侧边面板；返回键和点空白处都能关掉 */
@Composable
internal fun BigPanelHost(state: BigPanelState, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val panel = state.content
    val slide = remember { Animatable(0f) }
    // 关掉以后先不拿走，等它滑出去；这段时间里焦点已经回到下面那一层
    var leaving by remember { mutableStateOf<BigPanelContent?>(null) }
    SideEffect { if (panel != null) leaving = panel }
    LaunchedEffect(panel != null) {
        if (panel != null) {
            slide.animateTo(1f, NeriMotion.smooth())
        } else {
            slide.animateTo(0f, tween(PanelLeaveMillis))
            leaving = null
        }
    }
    Box(modifier) {
        BigFocusLayer(covered = panel != null, modifier = Modifier.fillMaxSize(), content = content)
        (panel ?: leaving)?.let { BigSidePanel(it, open = panel != null, slide, state::close) }
    }
}

/** 打开时停在第一项。面板里换了一步，拿着焦点的那项没了，就从新内容的第一项接着来 */
@Composable
private fun BigPanelFocus(panel: BigPanelContent, requester: FocusRequester, focused: () -> Boolean) = LaunchedEffect(panel) {
    requester.requestWhenLaidOut()
    snapshotFlow(focused).collectLatest { inside ->
        if (inside) return@collectLatest
        // 输入框会自己去拿焦点，等它几帧
        repeat(PanelLostFrames) { withFrameNanos { } }
        repeat(PanelFocusTries) {
            if (focused() || requester.requestWhenLaidOut(frames = 1)) return@collectLatest
            delay(PanelFocusRetryMillis)
        }
    }
}

private const val PanelLostFrames = 4
private const val PanelFocusTries = 80
private const val PanelFocusRetryMillis = 90L
private const val PanelLeaveMillis = 170
private val PanelWidth = 360.dp

/** 标题和下面各行的字对齐，行自己左右留 18dp */
private val PanelTextInset = 18.dp

/** 窄屏上旁边要留一条，点那里就能关掉 */
private const val PanelMaxFraction = 0.86f

@Composable
private fun BoxScope.BigSidePanel(panel: BigPanelContent, open: Boolean, slide: Animatable<Float, AnimationVector1D>, onClose: () -> Unit) {
    val window = LocalWindowInfo.current.containerSize
    val width = minOf(PanelWidth, with(LocalDensity.current) { window.width.toDp() } * PanelMaxFraction)
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    if (open) {
        BigPanelFocus(panel, requester) { focused }
        OnKeysReturn { if (!focused) requester.requestWhenLaidOut() }
    }
    BigBackHandler(enabled = open, onBack = onClose)
    Box(
        Modifier
            .matchParentSize()
            .graphicsLayer { alpha = slide.value.coerceIn(0f, 1f) }
            .background(Color.Black.copy(alpha = 0.55f))
            .then(if (open) Modifier.pointerInput(onClose) { detectTapGestures { onClose() } } else Modifier)
    )
    CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalBigFocusMemory provides null
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(width)
                .graphicsLayer { translationX = (1f - slide.value).coerceAtLeast(0f) * size.width }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, BigPanelShape)
                .pointerInput(Unit) { detectTapGestures { } }
                .onFocusChanged { focused = it.hasFocus }
                .focusRequester(requester)
                .inertWhile(!open)
                .focusTrap()
                .bigKeyboardPadding()
                .padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 16.dp)
        ) {
            BigSectionTitle(panel.title, Modifier.padding(horizontal = PanelTextInset))
            if (!panel.subtitle.isNullOrBlank()) {
                BigLine(panel.subtitle, BigText.label, Modifier.padding(start = PanelTextInset, end = PanelTextInset, top = 2.dp), scrolling = true, alpha = 0.7f)
            }
            BigLeavingContent(!open) { Column(Modifier.padding(top = 14.dp).weight(1f), content = panel.body) }
        }
    }
}
