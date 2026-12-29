package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.ui.component.common.rememberWidestLabel
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticFilledTonalButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

internal const val SELECTION_TRAY_TAG = "selection_queue_tray"

private val TrayMargin = 16.dp
private val TrayButtonHeight = 44.dp
private val ToolIconSize = 24.dp

/** 按钮的圆角半径加上它到托盘边缘的距离，里外两条弧线同心 */
private val TrayCorner = TrayButtonHeight / 2 + SelectionTrayEdge
private const val TRAY_REST_SCALE = 0.9f

/** 透明度比位移先到位，托盘升到一半时已经看得清 */
private const val TRAY_FADE_SPEED = 1.8f

/** 托盘上的一个图标按钮，[shown] 变化时别的图标平滑地让开 */
@Immutable
internal class SelectionTool(
    val icon: ImageVector,
    @param:StringRes val label: Int,
    val shown: Boolean = true,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * 选中歌曲后从迷你播放器上方升起的托盘：最近选中的封面、收藏和下载这些图标，还有放进播放队列的两个按钮
 *
 * [rise] 是升起的进度，只在绘制时读取。[available] 是页面的宽度，[short] 是横放的手机。托盘排好以后把高度写进 [size]。
 * [glass] 是页面的取样层，开启高级模糊时才有，托盘的底换成毛玻璃
 */
@Composable
internal fun SelectionQueueTray(
    songs: List<SongItem>,
    rise: State<Float>,
    available: Dp,
    onQueue: (QueueInsertPlacement) -> Unit,
    modifier: Modifier = Modifier,
    tools: List<SelectionTool> = emptyList(),
    short: Boolean = false,
    size: MutableState<Dp>? = null,
    glass: AdvancedGlassBackdrop? = null,
) {
    val labels = listOf(stringResource(R.string.selection_queue_next), stringResource(R.string.selection_queue_end))
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    // 下载按钮会随着选中的歌出现和消失，留好它的位置，托盘不跟着换排法
    val plan = rememberTrayPlan(available - TrayMargin * 2, tools.size, short, labels, labelStyle)
    if (size != null) SideEffect { size.value = plan.height }
    val style = labelStyle.scaled(plan.labelScale)
    val look = if (glass == null) trayLook() else trayLook().onGlass()
    val shape = neriRoundedShape(TrayCorner)
    val order = remember { SelectionTickOrder<SongItem>() }
    Surface(
        color = if (glass == null) look.color else Color.Transparent,
        contentColor = contentColorFor(look.color),
        shape = shape,
        border = look.border,
        modifier = modifier
            .padding(horizontal = TrayMargin)
            .width(plan.width)
            .graphicsLayer {
                val progress = rise.value
                val scale = lerp(TRAY_REST_SCALE, 1f, progress)
                scaleX = scale
                scaleY = scale
                translationY = (1f - progress) * (this.size.height + SelectionTrayGap.toPx())
                alpha = trayAlpha(progress)
                shadowElevation = look.elevation.toPx()
                ambientShadowColor = look.ambientShadow
                spotShadowColor = look.spotShadow
                this.shape = shape
                clip = true
            }
            .testTag(SELECTION_TRAY_TAG),
    ) {
        Box(propagateMinConstraints = true) {
            if (glass != null) {
                SelectionTrayGlass(glass, look.color, shape, opacity = { trayAlpha(rise.value) }, Modifier.matchParentSize())
            }
            TrayContent(
                plan, tools,
                erasing = glass != null && plan.showCovers,
                covers = { place ->
                    SelectionCoverStack(
                        songs = remember(songs, plan.covers) { order.latest(songs, plan.covers) { it.stableKey() } },
                        ring = look.color.takeIf { glass == null },
                        modifier = place.padding(start = SelectionCoverStart)
                    )
                },
                buttons = { QueueButtons(plan, labels, style, onQueue) }
            )
        }
    }
}

@Composable
private fun rememberTrayPlan(available: Dp, tools: Int, short: Boolean, labels: List<String>, style: TextStyle): SelectionTrayPlan {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    return remember(available, tools, short, labels, style, density, measurer) {
        planSelectionTray(available, tools, short, density.fontScale) { scale ->
            with(density) { labels.sumOf { measurer.measure(it, style.scaled(scale), maxLines = 1).size.width }.toDp() }
        }
    }
}

/** 字距要跟着字号一起缩，不然长的文字仍然放不下 */
private fun TextStyle.scaled(scale: Float): TextStyle =
    copy(fontSize = fontSize * scale, letterSpacing = if (letterSpacing.isSpecified) letterSpacing * scale else letterSpacing)

private fun trayAlpha(progress: Float): Float = (progress * TRAY_FADE_SPEED).coerceIn(0f, 1f)

@Composable
private fun TrayContent(
    plan: SelectionTrayPlan,
    tools: List<SelectionTool>,
    erasing: Boolean,
    covers: @Composable (Modifier) -> Unit,
    buttons: @Composable RowScope.() -> Unit
) {
    // 玻璃上封面之间的空隙是擦出来的，单独一层才不会擦到下面的托盘和页面
    val layer = (if (erasing) Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen) else Modifier).height(plan.height)
    if (plan.stacked) {
        Column(layer.padding(SelectionTrayEdge), Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth().height(SelectionToolSize), verticalAlignment = Alignment.CenterVertically) {
                if (plan.showCovers) covers(Modifier.weight(1f))
                ToolButtons(tools, plan.toolSize, if (plan.showCovers) Modifier else Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = buttons)
        }
    } else {
        Row(layer.padding(horizontal = SelectionTrayEdge), verticalAlignment = Alignment.CenterVertically) {
            if (plan.showCovers) covers(Modifier.weight(1f))
            ToolButtons(tools, plan.toolSize, Modifier)
            Spacer(Modifier.width(SelectionTrayButtonGap))
            buttons()
        }
    }
}

@Composable
private fun ToolButtons(tools: List<SelectionTool>, size: Dp, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly) {
        tools.forEach { tool ->
            AnimatedVisibility(
                visible = tool.shown,
                enter = fadeIn(NeriMotion.smooth()) + expandHorizontally(NeriMotion.smooth()),
                exit = fadeOut(NeriMotion.snappy()) + shrinkHorizontally(NeriMotion.smooth())
            ) {
                HapticIconButton(onClick = tool.onClick, modifier = Modifier.size(size), enabled = tool.enabled) {
                    Icon(tool.icon, stringResource(tool.label), Modifier.size(ToolIconSize))
                }
            }
        }
    }
}

@Composable
private fun RowScope.QueueButtons(
    plan: SelectionTrayPlan,
    labels: List<String>,
    style: TextStyle,
    onQueue: (QueueInsertPlacement) -> Unit
) {
    // 两排时按钮占满一排：放得下就一样宽，放不下再按文字的长短分，不然长的那个会被截断
    // 字宽不完全随字号等比缩小，所以按缩好以后的字来量
    val needed = labels.map { plan.buttonWidth(rememberWidestLabel(listOf(it), style)) }
    val even = needed.max() * 2 + SelectionTrayButtonGap + SelectionTrayEdge * 2 <= plan.width
    fun place(width: Dp) = Modifier.height(TrayButtonHeight)
        .then(if (plan.stacked) Modifier.weight(if (even) 1f else width.value) else Modifier)
    val padding = PaddingValues(horizontal = plan.buttonPadding)
    HapticFilledTonalButton(
        onClick = { onQueue(QueueInsertPlacement.NEXT) },
        contentPadding = padding,
        modifier = place(needed[0]),
    ) { TrayButtonContent(Icons.AutoMirrored.Rounded.PlaylistPlay.takeIf { plan.showIcons }, labels[0], style) }
    Spacer(Modifier.width(SelectionTrayButtonGap))
    HapticButton(
        onClick = { onQueue(QueueInsertPlacement.END) },
        contentPadding = padding,
        modifier = place(needed[1]),
    ) { TrayButtonContent(Icons.AutoMirrored.Rounded.QueueMusic.takeIf { plan.showIcons }, labels[1], style) }
}

@Immutable
private class TrayLook(val color: Color, val border: BorderStroke?, val elevation: Dp, val ambientShadow: Color, val spotShadow: Color) {
    /** 玻璃是透的，阴影会从里面露出来显得脏，与迷你播放器一样不要 */
    @Composable
    fun onGlass() = TrayLook(color, border.takeUnless { hasGlassRim() }, 0.dp, ambientShadow, spotShadow)
}

/** 简洁风格里托盘、迷你播放器和悬浮底栏上下排在一起，底色、描边和阴影用同一套 */
@Composable
private fun trayLook(): TrayLook {
    val colors = MaterialTheme.colorScheme
    if (!NeriDesign.isClean) {
        return TrayLook(colors.surfaceContainerHigh, null, 6.dp, DefaultShadowColor, DefaultShadowColor)
    }
    val dark = colors.surface.luminance() < 0.5f
    return TrayLook(
        color = colors.surfaceContainerLow,
        border = BorderStroke(0.5.dp, colors.onSurface.copy(alpha = 0.08f)),
        elevation = 18.dp,
        ambientShadow = Color.Black.copy(alpha = 0.06f),
        spotShadow = Color.Black.copy(alpha = if (dark) 0.3f else 0.12f)
    )
}

@Composable
private fun TrayButtonContent(icon: ImageVector?, label: String, style: TextStyle) {
    if (icon != null) {
        Box(Modifier.padding(end = SelectionTrayIconGap)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(SelectionTrayIconSize))
        }
    }
    Text(label, style = style, maxLines = 1, softWrap = false)
}
