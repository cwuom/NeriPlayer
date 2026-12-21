package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicExternalOn
import androidx.compose.material.icons.outlined.MicExternalOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.common.R as CoreCommonR

private const val PULSE_MILLIS = 720
private const val PULSE_MIN_ALPHA = 0.35f
// 切歌或跳转后的等待可能只有半秒左右，这么短不值得让图标动一下；接近一秒还没好才提示
private const val PULSE_DELAY_MILLIS = 800L
private const val PULSE_SETTLE_MILLIS = 300
private const val ACTIVE_HALO_ALPHA = 0.18f
private val ButtonTouchSize = 40.dp
private val AlertDotSize = 6.dp

/**
 * 播放页工具栏上的卡拉 OK 按钮：轻点开关，长按打开调节面板
 * 还没有下载模型时轻点也会打开面板。面板状态由按钮自己保存，放进任何工具栏都能直接用
 */
@Composable
internal fun KaraokeToolbarButton(
    iconSize: Dp,
    activeColor: Color,
    normalColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onOpenPanel: (() -> Unit)? = null
) {
    val controller = remember { Karaoke.controllerOrNull() }
    if (controller == null) {
        KaraokeButtonFace(KaraokeUiState(), iconSize, activeColor, normalColor, modifier, enabled = false, {}, {})
        return
    }
    val state by controller.state.collectAsStateWithLifecycle()
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    var hintVisible by remember { mutableStateOf(false) }
    // 打开过面板就已经知道长按的用途，之后不再提示
    val openPanel = {
        if (onOpenPanel == null) panelOpen = true else onOpenPanel()
        hintVisible = false
        controller.updateSettings { it.copy(panelHintSeen = true) }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        KaraokeButtonFace(
            state = state,
            iconSize = iconSize,
            activeColor = activeColor,
            normalColor = normalColor,
            modifier = Modifier,
            enabled = enabled,
            onClick = {
                val enabling = !state.enabled
                if (!controller.setEnabled(enabling)) openPanel() else hintVisible = enabling && !state.settings.panelHintSeen
            },
            onLongClick = openPanel
        )
        if (hintVisible) {
            KaraokeHintBubble {
                hintVisible = false
                controller.updateSettings { it.copy(panelHintSeen = true) }
            }
        }
    }
    if (panelOpen) {
        KaraokeSheet(controller = controller, state = state, onDismiss = { panelOpen = false })
    }
}

/** 按钮的外观，不依赖总控，测试里可以直接给状态 */
@Composable
internal fun KaraokeButtonFace(
    state: KaraokeUiState,
    iconSize: Dp,
    activeColor: Color,
    normalColor: Color,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val tone = karaokeButtonTone(state)
    val tint by animateColorAsState(
        targetValue = if (tone == KaraokeButtonTone.OFF) normalColor else activeColor,
        label = "karaoke_button_tint"
    )
    // 开启时垫一层同色底，一眼就能看出当前是不是卡拉 OK
    val halo by animateFloatAsState(
        targetValue = if (tone == KaraokeButtonTone.OFF) 0f else ACTIVE_HALO_ALPHA,
        label = "karaoke_button_halo"
    )
    val pulse = rememberKaraokePulse(busy = tone == KaraokeButtonTone.BUSY)
    val status = karaokeStatusLine(state)
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(ButtonTouchSize)
            .clip(CircleShape)
            .drawBehind { drawRect(activeColor, alpha = halo) }
            .combinedClickable(
                enabled = enabled,
                role = Role.Switch,
                onClickLabel = stringResource(CoreCommonR.string.karaoke_toggle_action),
                onLongClickLabel = stringResource(CoreCommonR.string.karaoke_panel_action),
                hapticFeedbackEnabled = false,
                onLongClick = {
                    context.performHapticFeedback(HapticFeedbackEffect.Heavy)
                    onLongClick()
                },
                onClick = {
                    context.performHapticFeedback(HapticFeedbackEffect.Click)
                    onClick()
                }
            )
            .semantics { stateDescription = status }
            .testTag("karaokeToolbarButton"),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (tone == KaraokeButtonTone.OFF) Icons.Outlined.MicExternalOn else Icons.Filled.MicExternalOn,
            contentDescription = stringResource(CoreCommonR.string.karaoke_title),
            tint = tint,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer { alpha = pulse.value }
        )
        if (tone == KaraokeButtonTone.BLOCKED) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer {
                        translationX = -AlertDotSize.toPx()
                        translationY = AlertDotSize.toPx()
                    }
                    .size(AlertDotSize)
                    .background(MaterialTheme.colorScheme.error, CircleShape)
            )
        }
    }
}

/**
 * 忙碌时图标的呼吸透明度，始终从当前值接着变化，开始和结束都不会跳变
 * 系统关闭动画时，无限动画会直接停在最暗处，忙碌期间保持静止的暗色
 */
@Composable
private fun rememberKaraokePulse(busy: Boolean): State<Float> {
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(busy) {
        if (alpha.value < 1f) alpha.animateTo(1f, tween(PULSE_SETTLE_MILLIS))
        if (!busy) return@LaunchedEffect
        delay(PULSE_DELAY_MILLIS)
        alpha.animateTo(PULSE_MIN_ALPHA, infiniteRepeatable(tween(PULSE_MILLIS), RepeatMode.Reverse))
    }
    return alpha.asState()
}

@Composable
internal fun karaokeStatusLine(state: KaraokeUiState): String {
    val text = karaokeStatusText(state)
    if (text != CoreCommonR.string.karaoke_status_mix) return stringResource(text)
    return stringResource(
        text,
        formatKaraokeLevel(state.settings.vocalLevel),
        formatKaraokeLevel(state.settings.accompanimentLevel)
    )
}
