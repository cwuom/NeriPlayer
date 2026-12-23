package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import moe.ouom.neriplayer.ui.component.control.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.neriRipple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val ImportButtonHeight = 52.dp
internal val ImportDockMargin = 12.dp

/** 操作栏本身的高度：一行按钮加上下各 8dp */
internal val ImportDockHeight = ImportButtonHeight + 16.dp

/** 固定在页面底部的操作区，放在滚动区域之外，不会盖住内容 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportBottomBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // 键盘弹出时底栏已经被盖住，不用再给它让位置
    val bottomInset = if (WindowInsets.isImeVisible) 0.dp else LocalMiniPlayerHeight.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ImportPagePadding)
            .padding(top = 8.dp, bottom = bottomInset + 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

/** 悬浮在列表上方的操作栏：左边是当前状态，右边是这一步的动作 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportDock(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    // 键盘弹出时底栏已经被盖住，不用再给它让位置
    val bottomInset = if (WindowInsets.isImeVisible) 0.dp else LocalMiniPlayerHeight.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ImportPagePadding)
            .padding(bottom = bottomInset + ImportDockMargin),
        shape = RoundedCornerShape(34.dp),
        color = when {
            clean -> colors.surfaceContainerHigh
            colors.background.luminance() < 0.5f -> colors.surfaceContainerHighest
            else -> colors.surfaceContainerLowest
        },
        shadowElevation = if (clean) 2.dp else 8.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = if (clean) 0.6f else 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                RollingText(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            action()
        }
    }
}

internal enum class ImportButtonTone { PRIMARY, TINTED, NEUTRAL }

/** 各级按钮共用一个：同一位置的动作变化时，底色和文字原地过渡 */
@Composable
internal fun ImportButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: ImportButtonTone = ImportButtonTone.PRIMARY,
    /** 会进入下一步的动作带箭头 */
    forward: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val container by animateColorAsState(
        targetValue = when {
            !enabled || tone == ImportButtonTone.NEUTRAL -> colors.onSurface.copy(alpha = 0.1f)
            tone == ImportButtonTone.TINTED -> colors.primary.copy(alpha = 0.12f)
            else -> colors.primary
        },
        label = "playlist-import-button-container"
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> colors.onSurface.copy(alpha = 0.38f)
            tone == ImportButtonTone.NEUTRAL -> colors.onSurface
            tone == ImportButtonTone.TINTED -> colors.primary
            else -> colors.onPrimary
        },
        label = "playlist-import-button-content"
    )
    Button(
        onClick = {
            context.performHapticFeedback(HapticFeedbackEffect.Click)
            onClick()
        },
        modifier = modifier.importPressScale(interaction, enabled).heightIn(min = ImportButtonHeight),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container,
            disabledContentColor = content
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
        interactionSource = interaction
    ) {
        AnimatedContent(
            targetState = text to forward,
            transitionSpec = {
                fadeIn(tween(180, delayMillis = 50)).togetherWith(fadeOut(tween(90))).using(SizeTransform(clip = false))
            },
            contentAlignment = Alignment.Center,
            label = "playlist-import-button-text"
        ) { (label, arrow) ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (arrow) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 勾选圈：底色从圆心铺开，对勾跟着一笔画出来。还没匹配完的歌先显示空圈 */
@Composable
internal fun ImportCheck(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val fill by animateFloatAsState(if (checked) 1f else 0f, NeriMotion.snappy(), label = "playlist-import-check-fill")
    val stroke by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (checked) tween(260, delayMillis = 90, easing = NeriMotion.Emphasized) else tween(90),
        label = "playlist-import-check-stroke"
    )
    val ring = colors.onSurface.copy(alpha = if (enabled) 0.32f else 0.14f)
    Canvas(
        modifier = modifier
            .semantics { contentDescription = label }
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = neriRipple(bounded = false, radius = 22.dp),
                enabled = enabled,
                role = Role.Checkbox
            ) {
                context.performHapticFeedback(HapticFeedbackEffect.Tick)
                onCheckedChange(it)
            }
            .size(48.dp)
            .padding(11.dp)
    ) {
        val ringWidth = 1.5.dp.toPx()
        drawCircle(ring, radius = (size.minDimension - ringWidth) / 2f, style = Stroke(ringWidth))
        if (fill > 0f) drawCircle(colors.primary, radius = size.minDimension / 2f * fill.coerceAtMost(1f))
        drawImportCheckMark(colors.onPrimary, stroke)
    }
}

/** 对勾分两笔，按长度比例先后画出 */
internal fun DrawScope.drawImportCheckMark(color: Color, progress: Float) {
    if (progress <= 0f) return
    val start = Offset(size.width * 0.29f, size.height * 0.52f)
    val corner = Offset(size.width * 0.44f, size.height * 0.66f)
    val end = Offset(size.width * 0.72f, size.height * 0.36f)
    val firstStroke = 0.34f
    val width = 2.dp.toPx()
    val first = (progress / firstStroke).coerceAtMost(1f)
    drawLine(color, start, lerp(start, corner, first), width, StrokeCap.Round)
    if (progress <= firstStroke) return
    val second = (progress - firstStroke) / (1f - firstStroke)
    drawLine(color, corner, lerp(corner, end, second), width, StrokeCap.Round)
}
