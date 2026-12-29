package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.window.DialogProperties

private val CompactWindowHeight = 480.dp
// 再矮的话，上下排时标题和按钮会占满弹窗，正文一行都看不到，窄一些也只能分左右
private val ShallowWindowHeight = 360.dp

@Composable
internal fun useCompactAlertLayout(): Boolean {
    // 字越大，标题和按钮换行越多，留给正文的就越少
    val shallow = ShallowWindowHeight * LocalDensity.current.fontScale.coerceAtLeast(1f)
    return LocalWindowInfo.current.containerDpSize.run {
        isSpecified && height > 0.dp && height < CompactWindowHeight && (width >= CompactWindowHeight || height < shallow)
    }
}

private val SidePadding = 24.dp
private val TopPadding = 22.dp
private val PaneGap = 24.dp
private val TitleGap = 12.dp
private val ActionGap = 18.dp
private val IconGap = 10.dp
private val ActionPaneWidth = 176.dp

/** 键盘弹出以后只剩一小条，内容放不下时上下的留白都让给它 */
private val TightHeight = 220.dp
private val TightPadding = 4.dp

/** 再窄的话一行放不下几个字，不如分左右 */
private val MinStackedWidth = 240.dp

/**
 * 横屏手机和小窗里的弹窗
 *
 * 放得下就和竖屏一样，标题、正文、按钮从上往下排。正文太长或者键盘占了地方，才把标题和按钮挪到左边，
 * 正文用满整个高度。两种排法里正文一样宽，换来换去时输入框还是原来那个，焦点和光标都在
 */
@Composable
internal fun CompactAlertContent(
    icon: @Composable (() -> Unit)?,
    title: @Composable (() -> Unit)?,
    text: @Composable () -> Unit,
    iconColor: Color,
    titleColor: Color,
    textColor: Color,
    actions: @Composable () -> Unit
) = Layout(
    contents = listOf(
        { if (icon != null) CompositionLocalProvider(LocalContentColor provides iconColor) { Box { icon() } } },
        {
            if (title != null) CompositionLocalProvider(LocalContentColor provides titleColor) {
                ProvideTextStyle(MaterialTheme.typography.titleLarge) { Box(Modifier.verticalScroll(rememberScrollState())) { title() } }
            }
        },
        { CompositionLocalProvider(LocalContentColor provides textColor) { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { Box { text() } } } },
        { Box(Modifier.verticalScroll(rememberScrollState())) { actions() } }
    ),
    measurePolicy = CompactAlertPolicy
)

private const val UnboundedRoom = 1 shl 15

private object CompactAlertPolicy : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val (icons, titles, texts, buttons) = measurables
        // 标题和按钮自己能滚动，量它们时高度必须有个头
        val full = if (constraints.hasBoundedHeight) constraints.maxHeight else UnboundedRoom
        val tight = full < TightHeight.roundToPx()
        // 正文的留白一点点地让，键盘高一小截时按钮才不会反而往下掉
        val padding = (TopPadding.roundToPx() + (full - TightHeight.roundToPx()) / 2).coerceIn(TightPadding.roundToPx(), TopPadding.roundToPx())
        val edge = SidePadding.roundToPx()
        val gap = PaneGap.roundToPx()
        val inner = (constraints.maxWidth - edge * 2).coerceAtLeast(0)
        val side = minOf(ActionPaneWidth.roundToPx(), (inner - gap).coerceAtLeast(0) * 2 / 5)
        val room = (full - padding * 2).coerceAtLeast(0)
        val bodyWidth = (inner - gap - side).coerceAtLeast(0)
        val body = texts.single().measure(Constraints(maxWidth = bodyWidth, maxHeight = room))
        val icon = icons.singleOrNull()?.measure(Constraints(maxWidth = inner, maxHeight = room))
        val slots = CompactAlertSlots(icon, titles.singleOrNull(), body, buttons.single(), padding, edge)
        val stacked = !tight && bodyWidth >= MinStackedWidth.roundToPx() && with(slots) { stackedHeight(bodyWidth) } <= room
        return with(slots) { if (stacked) stack(bodyWidth, room) else split(side, bodyWidth, full) }
    }
}

private class CompactAlertSlots(
    private val icon: Placeable?, private val title: Measurable?, private val body: Placeable, private val actions: Measurable,
    private val padding: Int, private val edge: Int
) {
    private fun MeasureScope.titleStart(shown: Placeable? = icon): Int = shown?.let { it.width + IconGap.roundToPx() } ?: 0

    fun MeasureScope.stackedHeight(width: Int): Int {
        val titleHeight = title?.minIntrinsicHeight((width - titleStart()).coerceAtLeast(0)) ?: 0
        return header(titleHeight) + body.height + ActionGap.roundToPx() + actions.minIntrinsicHeight(width)
    }

    /** 标题这一行连同它和正文之间的空，没有标题时不留 */
    private fun MeasureScope.header(titleHeight: Int, shown: Placeable? = icon): Int =
        maxOf(titleHeight, shown?.height ?: 0).let { if (it == 0) 0 else it + TitleGap.roundToPx() }

    fun MeasureScope.stack(width: Int, room: Int): MeasureResult {
        val heading = title?.measure(Constraints(maxWidth = (width - titleStart()).coerceAtLeast(0), maxHeight = room))
        val top = header(heading?.height ?: 0)
        // 预估的行数可能比真的少，多出来的按钮在自己这一块里滚动，不能伸到弹窗外面
        val left = (room - top - body.height - ActionGap.roundToPx()).coerceAtLeast(0)
        val buttons = actions.measure(Constraints(maxWidth = width, maxHeight = left))
        val height = top + body.height + ActionGap.roundToPx() + buttons.height
        return layout(width + edge * 2, height + padding * 2) {
            placeHeader(icon, heading, edge, padding, top - TitleGap.roundToPx(), titleStart())
            body.placeRelative(edge, padding + top)
            buttons.placeRelative(edge + width - buttons.width, padding + height - buttons.height)
        }
    }

    /** 左边上面是标题、下面是按钮，分别和右边正文的头尾对齐。它们放不下时可以占用上下的留白，[full] 用不完再还回去 */
    fun MeasureScope.split(side: Int, width: Int, full: Int): MeasureResult {
        val room = (full - TightPadding.roundToPx() * 2).coerceAtLeast(0)
        val buttons = actions.measure(Constraints(maxWidth = side, maxHeight = room))
        val left = (room - buttons.height - TitleGap.roundToPx()).coerceAtLeast(0)
        // 按钮以外剩的高度连图标都放不下时不画图标，不能让它把按钮挤出去
        val shown = icon?.takeIf { it.height <= left }
        val heading = title?.measure(Constraints(maxWidth = (side - titleStart(shown)).coerceAtLeast(0), maxHeight = left))
        val height = maxOf(body.height, header(heading?.height ?: 0, shown) + buttons.height)
        val bodyStart = edge + side + PaneGap.roundToPx()
        val margin = ((full - height) / 2).coerceIn(TightPadding.roundToPx(), TopPadding.roundToPx())
        return layout(bodyStart + width + edge, height + margin * 2) {
            placeHeader(shown, heading, edge, margin, maxOf(heading?.height ?: 0, shown?.height ?: 0), titleStart(shown))
            buttons.placeRelative(edge, margin + height - buttons.height)
            body.placeRelative(bodyStart, margin + (height - body.height) / 2)
        }
    }

    private fun Placeable.PlacementScope.placeHeader(icon: Placeable?, heading: Placeable?, x: Int, y: Int, height: Int, titleStart: Int) {
        icon?.let { it.placeRelative(x, y + (height - it.height) / 2) }
        heading?.let { it.placeRelative(x + titleStart, y + (height - it.height) / 2) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactMaterialAlertDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties,
    modifier: Modifier,
    shape: Shape,
    containerColor: Color,
    tonalElevation: Dp,
    content: @Composable () -> Unit
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        properties = properties,
        content = localizedWindowContent {
            ApplyOverlayWindowNavigationBarPolicy()
            Surface(shape = shape, color = containerColor, tonalElevation = tonalElevation, content = content)
        }
    )
}

@Composable
internal fun CompactMaterialActions(
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)?,
    neutralButton: @Composable (() -> Unit)?
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        dismissButton?.invoke()
        neutralButton?.invoke()
        CompositionLocalProvider(LocalDialogButtonSlot provides DialogButtonSlot.Confirm, content = confirmButton)
    }
}
