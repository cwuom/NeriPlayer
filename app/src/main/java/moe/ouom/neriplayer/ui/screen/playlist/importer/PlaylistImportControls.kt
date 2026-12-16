package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 主按钮底色：Material 下从主色过渡到第三色，Clean 保持纯色 */
@Composable
internal fun importAccentBrush(): Brush {
    val colors = MaterialTheme.colorScheme
    return if (NeriDesign.isClean) {
        SolidColor(colors.primary)
    } else {
        Brush.linearGradient(listOf(colors.primary, lerp(colors.primary, colors.tertiary, 0.6f)))
    }
}

/** 每一步里最重要的那个按钮 */
@Composable
internal fun ImportPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = Icons.AutoMirrored.Rounded.ArrowForward,
    height: Dp = 52.dp
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "playlist-import-button-scale"
    )
    val content by animateColorAsState(
        targetValue = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f),
        label = "playlist-import-button-content"
    )
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(height)
            .clip(CircleShape)
            .background(if (enabled) importAccentBrush() else SolidColor(colors.onSurface.copy(alpha = 0.07f)))
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.onPrimary),
                enabled = enabled,
                role = Role.Button
            ) {
                context.performHapticFeedback(HapticFeedbackEffect.Confirm)
                onClick()
            }
            .padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (icon != null) {
            Spacer(Modifier.width(8.dp))
            Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        }
    }
}

/** 次要动作：同样的胶囊外形，只铺一层很淡的底 */
@Composable
internal fun ImportSoftButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    height: Dp = 44.dp
) {
    val context = LocalContext.current
    Row(
        modifier = modifier
            .height(height)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.12f))
            .clickable(role = Role.Button) {
                context.performHapticFeedback(HapticFeedbackEffect.Click)
                onClick()
            }
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1
        )
    }
}

/**
 * 悬浮在页面底部的操作坞：左边说现在的状态，右边放这一步的动作。
 * 三个阶段共用同一个位置，眼睛不用到处找按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportDock(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    emphasized: Boolean = true,
    action: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    val scrim = if (LocalHasCustomBackground.current) Color.Transparent else colors.background
    // 键盘弹出时底栏已经被盖住，不用再给它让位置
    val bottomInset = if (WindowInsets.isImeVisible) 0.dp else LocalMiniPlayerHeight.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to scrim.copy(alpha = 0f), 0.55f to scrim))
            .padding(horizontal = NeriDesign.tokens.pageHorizontalPadding)
            .padding(top = 28.dp, bottom = bottomInset + 12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(32.dp),
            color = when {
                clean -> colors.surfaceContainerHigh
                colors.background.luminance() < 0.5f -> colors.surfaceContainerHighest
                else -> colors.surfaceContainerLowest
            },
            shadowElevation = if (clean) 0.dp else 8.dp,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = if (clean) 0.6f else 0.35f))
        ) {
            Row(
                modifier = Modifier.padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    ImportRollingText(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (emphasized) colors.onSurface else colors.onSurfaceVariant
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                action()
            }
        }
    }
}

/** 数字变化时旧的往上滚走、新的从下面滚进来 */
@Composable
internal fun ImportRollingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier
) {
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = {
            (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220)))
                .togetherWith(slideOutVertically(tween(160)) { -it / 2 } + fadeOut(tween(120)))
        },
        label = "playlist-import-rolling-text"
    ) { current ->
        Text(text = current, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 圆形勾选：选中时填满主色，比系统复选框更贴合封面列表 */
@Composable
internal fun ImportCheck(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val fill by animateColorAsState(
        targetValue = if (checked) colors.primary else Color.Transparent,
        label = "playlist-import-check-fill"
    )
    val ring by animateColorAsState(
        targetValue = if (checked) colors.primary else colors.outline.copy(alpha = 0.7f),
        label = "playlist-import-check-ring"
    )
    val markScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "playlist-import-check-mark"
    )
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics { contentDescription = label }
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 22.dp),
                role = Role.Checkbox
            ) {
                context.performHapticFeedback(HapticFeedbackEffect.Tick)
                onCheckedChange(it)
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(fill)
                .border(1.6.dp, ring, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier
                    .size(17.dp)
                    .graphicsLayer {
                        scaleX = markScale
                        scaleY = markScale
                        alpha = markScale.coerceIn(0f, 1f)
                    }
            )
        }
    }
}
