package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_UNITY
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val DISABLED_ALPHA = 0.45f
private const val UNITY_FRACTION = KARAOKE_LEVEL_UNITY / KARAOKE_LEVEL_MAX
private val BarHeight = 64.dp
private val UnityTickWidth = 2.dp
private val UnityTickHeight = 18.dp

/**
 * 整条都可以拖动的响度推杆：左侧是名称，右侧是数值，填充部分表示当前响度
 * 竖线标出原始响度的位置，拖到附近会吸附。相对拖动，手指落在哪里都不会让响度突变
 */
@Composable
internal fun KaraokeLevelBar(
    label: String,
    icon: ImageVector,
    level: Float,
    accent: Color,
    onAccent: Color,
    onLevelChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val context = LocalContext.current
    val currentLevel by rememberUpdatedState(level)
    val currentOnChange by rememberUpdatedState(onLevelChange)
    var dragging by remember { mutableStateOf(false) }
    var rawLevel by remember { mutableFloatStateOf(level) }
    val fraction by animateFloatAsState(
        targetValue = level / KARAOKE_LEVEL_MAX,
        animationSpec = if (dragging) snap() else NeriMotion.smooth(),
        label = "karaoke_level"
    )
    val apply: (Float) -> Unit = { raw ->
        val next = snapKaraokeLevel(raw)
        if (next != currentLevel) {
            if (isKaraokeLevelDetent(next)) context.performHapticFeedback(HapticFeedbackEffect.Tick)
            currentOnChange(next)
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(BarHeight)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ALPHA }
            .clip(NeriDesign.tokens.controlShape)
            .background(colors.surfaceContainerHighest)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { apply(it.x / size.width * KARAOKE_LEVEL_MAX) }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = {
                        rawLevel = currentLevel
                        dragging = true
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, amount ->
                    change.consume()
                    rawLevel = (rawLevel + amount / size.width * KARAOKE_LEVEL_MAX)
                        .coerceIn(KARAOKE_LEVEL_MIN, KARAOKE_LEVEL_MAX)
                    apply(rawLevel)
                }
            }
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = formatKaraokeLevel(level)
                progressBarRangeInfo = ProgressBarRangeInfo(level, KARAOKE_LEVEL_MIN..KARAOKE_LEVEL_MAX)
                if (!enabled) {
                    disabled()
                } else {
                    setProgress { target ->
                        apply(target)
                        true
                    }
                }
            }
    ) {
        LevelBarContent(label, icon, level, colors.onSurface, Modifier.drawBehind { drawUnityTick(colors.onSurface) })
        // 同样的内容再画一遍，只露出填充部分，文字压在填充边缘时两侧都清晰
        LevelBarContent(
            label = label,
            icon = icon,
            level = level,
            color = onAccent,
            modifier = Modifier
                .drawWithContent { clipRect(right = size.width * fraction) { this@drawWithContent.drawContent() } }
                .background(accent)
                .drawBehind { drawUnityTick(onAccent) }
        )
    }
}

private fun DrawScope.drawUnityTick(color: Color) {
    val height = UnityTickHeight.toPx()
    val width = UnityTickWidth.toPx()
    drawRect(
        color = color.copy(alpha = 0.28f),
        topLeft = Offset(size.width * UNITY_FRACTION - width / 2f, (size.height - height) / 2f),
        size = Size(width, height)
    )
}

@Composable
private fun LevelBarContent(label: String, icon: ImageVector, level: Float, color: Color, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = color,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatKaraokeLevel(level),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = color
        )
    }
}
