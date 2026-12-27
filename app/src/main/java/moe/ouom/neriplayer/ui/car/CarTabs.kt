package moe.ouom.neriplayer.ui.car

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigSelectOnFocus
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.BigBarFocus
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.rememberBigBarFocus
import moe.ouom.neriplayer.ui.component.common.rememberWidestLabel
import moe.ouom.neriplayer.ui.component.common.segmentedLabelScale
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val TabHeight = 60.dp
private val TabGap = 6.dp

/** 宽度够时图标和字排成一行，不够就叠起来，不让字被截断 */
private val InlineTabWidth = 128.dp
private val TabTextInset = 2.dp

/** 几个大按钮平分整行，最右边进驾驶模式；进了下一级时左边多出返回键，很多车机没有实体返回键 */
@Composable
internal fun CarTabs(
    sections: List<BigSection>,
    section: BigSection?,
    canGoBack: Boolean,
    requester: FocusRequester,
    onBack: () -> Unit,
    onSelect: (BigSection) -> Unit,
    onDrive: () -> Unit,
    movedByUser: () -> Boolean,
    modifier: Modifier = Modifier,
    focus: BigBarFocus = rememberBigBarFocus(section)
) = BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
    // 窄的时候返回键和驾驶模式不同时出现，栏目名字才放得下
    val roomy = (maxWidth - (TabHeight + TabGap) * 2) / sections.size >= InlineTabWidth
    Row(
        modifier = Modifier.fillMaxWidth().onFocusChanged { focus.inside = it.hasFocus }.focusRequester(requester).focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TabGap)
    ) {
        if (canGoBack) BigIconButton(
            Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CoreCommonR.string.action_back), onBack, size = TabHeight
        )
        CarSections(sections, section, onSelect, movedByUser, focus, Modifier.weight(1f))
        if (!canGoBack || roomy) BigIconButton(
            Icons.Rounded.DirectionsCar, stringResource(AppR.string.car_drive), onDrive, size = TabHeight
        )
    }
}

@Composable
private fun CarSections(
    sections: List<BigSection>, section: BigSection?, onSelect: (BigSection) -> Unit, movedByUser: () -> Boolean, focus: BigBarFocus, modifier: Modifier
) = BoxWithConstraints(modifier) {
    val inline = maxWidth / sections.size >= InlineTabWidth
    val label = stackedLabel(sections, maxWidth / sections.size - TabGap - TabTextInset * 2)
    // 用旋钮或方向键从内容回到这一排时，先停在当前栏目上
    val entry = Modifier.focusProperties { onEnter = { if (section != null) focus.selected.requestFocus() } }.focusGroup()
    Row(entry.then(Modifier.slidingTab(section?.let(sections::indexOf)?.takeIf { it >= 0 }, sections.size)), horizontalArrangement = Arrangement.spacedBy(TabGap)) {
        sections.forEach {
            key(it) {
                val current = it == section
                CarTab(it, current, label.takeUnless { inline }, (if (current) Modifier.focusRequester(focus.selected) else Modifier).weight(1f), movedByUser) {
                    focus.reached = it
                    onSelect(it)
                }
            }
        }
    }
}

/** 有的语言名字长，一格放不下时整排一起缩小 */
@Composable
private fun stackedLabel(sections: List<BigSection>, available: Dp): TextStyle {
    val widest = rememberWidestLabel(sections.map { stringResource(it.labelRes) }, BigText.label)
    return BigText.label.copy(fontSize = BigText.label.fontSize * segmentedLabelScale(widest, available))
}

/** 选中的底色从上一个栏目滑到这一个；看歌词和队列时哪个都没选，底色淡掉 */
@Composable
private fun Modifier.slidingTab(index: Int?, count: Int): Modifier {
    var last by remember { mutableIntStateOf(index ?: 0) }
    SideEffect { if (index != null) last = index }
    // 栏目多了或少了时宽度跟着变，底色直接出现在新位置，不从外面滑进来
    val at = key(count) { animateFloatAsState((index ?: last).toFloat(), NeriMotion.snappy(), label = "car_tab") }
    val shown = animateFloatAsState(if (index != null) 1f else 0f, NeriMotion.smooth(), label = "car_tab_shown")
    val color = BigSurfaceDefaults.selected().container
    return drawBehind {
        val gap = TabGap.toPx()
        val width = (size.width - gap * (count - 1)) / count
        val outline = BigMetrics.cardShape.createOutline(Size(width, size.height), layoutDirection, this)
        val left = at.value * (width + gap)
        translate(left = if (layoutDirection == LayoutDirection.Rtl) size.width - left - width else left) {
            drawOutline(outline, color, alpha = shown.value.coerceIn(0f, 1f))
        }
    }
}

@Composable
private fun CarTab(
    section: BigSection, current: Boolean, stacked: TextStyle?, modifier: Modifier, movedByUser: () -> Boolean, onClick: () -> Unit
) = BigSurface(
    onClick = onClick,
    shape = BigMetrics.cardShape,
    modifier = modifier.height(TabHeight).semantics { selected = current },
    colors = BigSurfaceDefaults.quiet(),
    role = Role.Tab,
    focusedScale = 1.03f
) { focused ->
    BigSelectOnFocus(focused, current) { if (movedByUser()) onClick() }
    val tint = if (current && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current
    val label = stringResource(section.labelRes)
    if (stacked == null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(section.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
            BigLine(label, BigText.title)
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(section.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
            BigLine(label, stacked)
        }
    }
}
