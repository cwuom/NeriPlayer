package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.R as AppR

internal class PanelAction(val text: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** 每一步底部放什么按钮；都交给同一条 [PanelActionBar]，换步骤时才接得上 */
@Composable
internal fun SongCompletionActions(
    session: SongCompletionSession?,
    start: PanelAction,
    coordinator: SongCompletionCoordinator,
    onDone: () -> Unit
) = PanelActionBar(
    secondary = when (session?.stage) {
        null -> null
        SongCompletionStage.ANALYZING -> PanelAction(stringResource(AppR.string.song_completion_stop_analyzing), onClick = coordinator::cancel)
        SongCompletionStage.SAVING -> PanelAction(stringResource(AppR.string.song_completion_stop_saving), onClick = coordinator::cancel)
        SongCompletionStage.REVIEW -> PanelAction(stringResource(CoreCommonR.string.action_cancel), onClick = coordinator::dismiss)
        SongCompletionStage.FINISHED -> if (session.failedCount == 0) null
        else PanelAction(stringResource(AppR.string.local_curation_retry_failed)) { coordinator.retryFailed() }
    },
    primary = when (session?.stage) {
        null -> start
        SongCompletionStage.ANALYZING, SongCompletionStage.SAVING -> null
        SongCompletionStage.REVIEW -> PanelAction(
            pluralStringResource(AppR.plurals.song_completion_save_count, session.selectedCount, session.selectedCount),
            enabled = session.selectedCount > 0
        ) { coordinator.save() }
        SongCompletionStage.FINISHED -> PanelAction(stringResource(CoreCommonR.string.action_done), onClick = onDone)
    }
)

/** [songs] 是照现在的选项会处理的歌 */
@Composable
internal fun startAction(songs: List<SongItem>, options: SongCompletionOptions, onStart: () -> Unit) = PanelAction(
    text = if (songs.isEmpty()) stringResource(AppR.string.song_completion_no_songs)
    else stringResource(AppR.string.song_completion_start) + " · " +
        pluralStringResource(AppR.plurals.song_completion_song_count, songs.size, songs.size),
    enabled = options.worksOn(songs),
    onClick = onStart
)

/**
 * 面板底部的按钮条，一直待在原地：换步骤时两个按钮此消彼长，文字跟着换，而不是整排重来
 *
 * 宽度还在变的时候不响应点击，连点「开始」不会顺手按到冒出来的「停止」
 */
@Composable
internal fun PanelActionBar(secondary: PanelAction?, primary: PanelAction?, modifier: Modifier = Modifier) {
    val target = primaryShare(secondary != null, primary != null)
    val share = remember { Animatable(target) }
    LaunchedEffect(target) { share.animateTo(target, NeriMotion.smooth()) }
    // 宽度变到一半时文字不能跟着折行，否则按钮会突然变高
    val settled by remember(target) { derivedStateOf { share.value == target } }
    val showSecondary by remember { derivedStateOf { share.value < 1f - HIDDEN_SHARE } }
    val showPrimary by remember { derivedStateOf { share.value > HIDDEN_SHARE } }
    val leaving = remember { LeavingActions() }
    leaving.remember(secondary, primary)
    Layout(
        modifier = modifier,
        content = {
            leaving.secondary?.takeIf { showSecondary || secondary != null }?.let { action ->
                MiuixSettingsOutlinedButton(
                    onClick = { if (secondary != null && settled) action.onClick() },
                    enabled = action.enabled,
                    modifier = Modifier.layoutId(SECONDARY)
                ) { ActionLabel(action.text, settled) }
            }
            leaving.primary?.takeIf { showPrimary || primary != null }?.let { action ->
                MiuixSettingsButton(
                    onClick = { if (primary != null && settled) action.onClick() },
                    enabled = action.enabled,
                    modifier = Modifier.layoutId(PRIMARY)
                ) { ActionLabel(action.text, settled) }
            }
        }
    ) { measurables, constraints ->
        val part = share.value.coerceIn(0f, 1f)
        val gap = 12.dp.toPx() * (min(part, 1f - part) * 5f).coerceAtMost(1f)
        val primaryWidth = ((constraints.maxWidth - gap) * part).roundToInt()
        val secondaryWidth = (constraints.maxWidth - gap - primaryWidth).roundToInt().coerceAtLeast(0)
        val buttons = measurables.associate { measurable ->
            val width = if (measurable.layoutId == PRIMARY) primaryWidth else secondaryWidth
            measurable.layoutId to measurable.measure(Constraints.fixedWidth(width))
        }
        layout(constraints.maxWidth, buttons.values.maxOfOrNull { it.height } ?: 0) {
            buttons[SECONDARY]?.placeRelativeWithLayer(0, 0) { alpha = buttonAlpha(1f - part, 1f - BOTH_PRIMARY_SHARE) }
            buttons[PRIMARY]?.placeRelativeWithLayer(constraints.maxWidth - primaryWidth, 0) { alpha = buttonAlpha(part, BOTH_PRIMARY_SHARE) }
        }
    }
}

/** 主按钮占多宽 */
internal fun primaryShare(hasSecondary: Boolean, hasPrimary: Boolean): Float = when {
    !hasPrimary -> 0f
    !hasSecondary -> 1f
    else -> BOTH_PRIMARY_SHARE
}

/** 两个都在时各占 [settledShare]，这时要完全显示；再窄就跟着淡掉，不等文字被挤坏 */
internal fun buttonAlpha(share: Float, settledShare: Float): Float =
    ((share / settledShare - 0.3f) / 0.7f).coerceIn(0f, 1f)

/** 正在缩回去的按钮已经没有动作了，还要记得它写着什么 */
private class LeavingActions {
    var secondary: PanelAction? = null
        private set
    var primary: PanelAction? = null
        private set

    fun remember(secondary: PanelAction?, primary: PanelAction?) {
        if (secondary != null) this.secondary = secondary
        if (primary != null) this.primary = primary
    }
}

/** 只有数字变时逐位滚动，换成另一句话时整句交替 */
@Composable
private fun ActionLabel(text: String, settled: Boolean) {
    AnimatedContent(
        targetState = text,
        modifier = if (settled) Modifier else Modifier.wrapContentWidth(unbounded = true),
        contentKey = { shown -> shown.filterNot(Char::isDigit) },
        transitionSpec = { swapText() },
        contentAlignment = Alignment.Center,
        label = "panel-action-label"
    ) { shown ->
        Box(contentAlignment = Alignment.Center) { RollingText(shown, LocalTextStyle.current, color = LocalContentColor.current) }
    }
}

private const val SECONDARY = "secondary"
private const val PRIMARY = "primary"
private const val BOTH_PRIMARY_SHARE = 0.6f
private const val HIDDEN_SHARE = 0.004f
