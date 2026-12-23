package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.PageButtonStyle
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.PageSwipe
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.ModChevron
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 一行右边的内容：数值、转圈或者箭头，再是单独的按钮和三个点 */
@Composable
internal fun RowScope.PageRowEnd(row: PageRow, scene: PageScene) {
    val action = row.action?.takeIf { row.enabled }
    if (row.value.isNotEmpty()) Text(
        row.value, Modifier.widthIn(max = 140.dp), style = MaterialTheme.typography.bodyMedium,
        color = quietInk, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
    if (rememberSlow(scene.isBusy(action))) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    else if (action != null && !row.danger && row.menu.isEmpty() && row.buttons.isEmpty()) ModChevron()
    // 这几个自己带着边距，和一行的边距叠在一起会离得太开
    if (row.menu.isNotEmpty() || row.buttons.isNotEmpty()) Row(Modifier.offset(x = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        row.buttons.forEach { PageRowButton(it, row.enabled, scene) }
        if (row.menu.isNotEmpty()) PageRowMenu(row, scene)
    }
}

@Composable
private fun PageRowButton(button: ModPageButton, enabled: Boolean, scene: PageScene) {
    val icon = rememberModIcon(button.icon)
    val action = button.action?.takeIf { enabled && button.enabled }
    if (icon == null) return PageButton(button.copy(action = action), scene)
    val busy = rememberSlow(scene.isBusy(action))
    HapticIconButton({ action?.let(scene.page::act) }, enabled = action != null && !busy) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(icon, button.title, Modifier.size(22.dp), if (button.style == PageButtonStyle.Danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
}

@Composable
private fun PageRowMenu(row: PageRow, scene: PageScene) {
    var open by remember { mutableStateOf(false) }
    Box {
        HapticIconButton({ open = true }, enabled = row.enabled) { Icon(Icons.Rounded.MoreVert, stringResource(CoreCommonR.string.cd_more)) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            row.menu.forEach { button -> PageMenuItem(button, scene) { open = false } }
        }
    }
}

@Composable
private fun PageMenuItem(button: ModPageButton, scene: PageScene, close: () -> Unit) {
    val danger = button.style == PageButtonStyle.Danger
    val ink = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified
    val icon = rememberModIcon(button.icon)
    DropdownMenuItem(
        text = { Text(button.title, color = ink) }, enabled = button.enabled && button.action != null,
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, tint = if (danger) ink else LocalContentColor.current) } },
        onClick = {
            close()
            button.action?.let(scene.page::act)
        }
    )
}

/** 往旁边滑一行，露出要做的事，滑够了松手就做。读屏时这两件事在操作列表里 */
@Composable
internal fun PageSwipeRow(swipe: PageSwipe?, scene: PageScene, content: @Composable () -> Unit) {
    if (swipe == null) return content()
    val slide = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val limit = with(LocalDensity.current) { SwipeReach.toPx() }
    val flip = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val ready by remember { derivedStateOf { abs(slide.value) >= limit * SWIPE_READY } }
    LaunchedEffect(ready) { if (ready) context.performHapticFeedback() }
    Box(
        Modifier.semantics { customActions = swipeActions(swipe, scene.page::act) }.draggable(
            rememberDraggableState { by -> scope.launch { slide.snapTo(swiped(slide.value, by * flip, swipe, limit)) } }, Orientation.Horizontal,
            onDragStopped = {
                if (ready) chosen(swipe, slide.value)?.usable?.let(scene.page::act)
                slide.animateTo(0f, NeriMotion.smooth())
            }
        )
    ) {
        chosen(swipe, slide.value)?.let { PageSwipeFace(it, slide.value, limit, flip, Modifier.matchParentSize()) }
        Box(Modifier.graphicsLayer { translationX = slide.value * flip }) { content() }
    }
}

/** 停用的按钮拉不出来，读屏的操作列表里也没有它 */
private val ModPageButton.usable: ModPageAction? get() = action?.takeIf { enabled }

internal fun chosen(swipe: PageSwipe, x: Float): ModPageButton? = if (x > 0f) swipe.start else if (x < 0f) swipe.end else null

/** 那一边没有东西时拉不动，拉过头以后越来越沉 */
internal fun swiped(x: Float, by: Float, swipe: PageSwipe, limit: Float): Float {
    val next = x + if (abs(x) > limit * SWIPE_READY && x * by > 0) by * HEAVY else by
    return next.coerceIn(if (swipe.end?.usable == null) 0f else -limit, if (swipe.start?.usable == null) 0f else limit)
}

private fun swipeActions(swipe: PageSwipe, act: (ModPageAction) -> Unit) = listOfNotNull(swipe.start, swipe.end).mapNotNull { button ->
    button.usable?.let { action ->
        CustomAccessibilityAction(button.title) {
            act(action)
            true
        }
    }
}

/** 只画露出来的那一条，上面的一行是半透明的也看得清 */
@Composable
private fun PageSwipeFace(button: ModPageButton, x: Float, limit: Float, flip: Int, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val danger = button.style == PageButtonStyle.Danger
    val fill = if (danger) scheme.errorContainer else scheme.primaryContainer
    val ink = if (danger) scheme.onErrorContainer else scheme.onPrimaryContainer
    val left = x * flip > 0
    val shown = (abs(x) / (limit * SWIPE_READY)).coerceIn(0f, 1f)
    Box(modifier.drawBehind { drawRect(fill, Offset(if (left) 0f else size.width - abs(x), 0f), Size(abs(x), size.height)) }) {
        Column(
            Modifier.align(if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight).width(SwipeReach * SWIPE_READY).graphicsLayer {
                alpha = shown
                scaleX = 0.7f + 0.3f * shown
                scaleY = scaleX
            },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            rememberModIcon(button.icon)?.let { Icon(it, contentDescription = null, Modifier.size(22.dp), tint = ink) }
            Text(button.title, color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val SwipeReach = 104.dp
private const val SWIPE_READY = 0.7f
private const val HEAVY = 0.3f
