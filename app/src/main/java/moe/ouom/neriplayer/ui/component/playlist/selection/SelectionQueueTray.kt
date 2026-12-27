package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.ui.component.common.rememberWidestLabel
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticFilledTonalButton
import moe.ouom.neriplayer.ui.theme.NeriDesign

internal const val SELECTION_TRAY_TAG = "selection_queue_tray"

private val TrayMargin = 16.dp
private val TrayButtonHeight = 44.dp
private const val TRAY_REST_SCALE = 0.9f

/** 透明度比位移先到位，托盘升到一半时已经看得清 */
private const val TRAY_FADE_SPEED = 1.8f

/**
 * 选中歌曲后从迷你播放器上方升起的托盘：左边叠放着刚选中的封面，右边把它们一次放进播放队列
 *
 * [rise] 是升起的进度，只在绘制时读取。[available] 是页面的宽度
 */
@Composable
internal fun SelectionQueueTray(
    songs: List<SongItem>,
    rise: State<Float>,
    available: Dp,
    onQueue: (QueueInsertPlacement) -> Unit,
    modifier: Modifier = Modifier,
) {
    val next = stringResource(R.string.selection_queue_next)
    val end = stringResource(R.string.selection_queue_end)
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val nextWidth = rememberWidestLabel(listOf(next), labelStyle)
    val endWidth = rememberWidestLabel(listOf(end), labelStyle)
    val plan = planSelectionTray(minOf(available - TrayMargin * 2, SelectionTrayMaxWidth), nextWidth + endWidth)
    val style = labelStyle.copy(fontSize = labelStyle.fontSize * plan.labelScale)
    val look = trayLook()
    Surface(
        color = look.color,
        shape = CircleShape,
        border = look.border,
        modifier = modifier
            .padding(horizontal = TrayMargin)
            .widthIn(max = SelectionTrayMaxWidth)
            .fillMaxWidth()
            .graphicsLayer {
                val progress = rise.value
                val scale = lerp(TRAY_REST_SCALE, 1f, progress)
                scaleX = scale
                scaleY = scale
                translationY = (1f - progress) * (size.height + SelectionTrayGap.toPx())
                alpha = (progress * TRAY_FADE_SPEED).coerceIn(0f, 1f)
                shadowElevation = look.elevation.toPx()
                ambientShadowColor = look.ambientShadow
                spotShadowColor = look.spotShadow
                shape = CircleShape
                clip = true
            }
            .testTag(SELECTION_TRAY_TAG),
    ) {
        Row(
            modifier = Modifier
                .height(SelectionTrayHeight)
                .padding(horizontal = SelectionTrayEdge),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (plan.showCovers) {
                val order = remember { SelectionTickOrder() }
                val covers = remember(songs) { order.latest(songs) { it.stableKey() } }
                SelectionCoverStack(covers, ring = look.color, modifier = Modifier.padding(start = SelectionCoverStart).weight(1f))
            }
            HapticFilledTonalButton(
                onClick = { onQueue(QueueInsertPlacement.NEXT) },
                contentPadding = TrayButtonPadding,
                modifier = trayButton(plan, nextWidth),
            ) { TrayButtonContent(Icons.AutoMirrored.Rounded.PlaylistPlay.takeIf { plan.showIcons }, next, style) }
            Spacer(Modifier.width(SelectionTrayButtonGap))
            HapticButton(
                onClick = { onQueue(QueueInsertPlacement.END) },
                contentPadding = TrayButtonPadding,
                modifier = trayButton(plan, endWidth),
            ) { TrayButtonContent(Icons.AutoMirrored.Rounded.QueueMusic.takeIf { plan.showIcons }, end, style) }
        }
    }
}

private val TrayButtonPadding = PaddingValues(horizontal = SelectionTrayButtonPadding)

/** 左边没有封面时两个按钮占满托盘。按文字的长短分，平分会把长的那个截断 */
private fun RowScope.trayButton(plan: SelectionTrayPlan, label: Dp): Modifier =
    Modifier.height(TrayButtonHeight).then(if (plan.showCovers) Modifier else Modifier.weight(plan.buttonWidth(label).value))

@Immutable
private class TrayLook(val color: Color, val border: BorderStroke?, val elevation: Dp, val ambientShadow: Color, val spotShadow: Color)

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
