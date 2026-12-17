package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_CPU_BUDGET_PERCENT_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_CPU_BUDGET_PERCENT_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LOOKAHEAD_SECONDS_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LOOKAHEAD_SECONDS_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_OVERLAP_PERCENT_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_OVERLAP_PERCENT_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_THREADS_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDeviceAdvice
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 占用调控：收起时只有一行摘要，展开后可以换档位、看实测数据、手动调每个参数 */
@Composable
internal fun KaraokePerformanceCard(
    state: KaraokeUiState,
    onChange: ((KaraokeSettings) -> KaraokeSettings) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val mode = state.settings.performanceMode
    KaraokeCard {
        Column {
            KaraokePerformanceHeader(state, expanded) { expanded = !expanded }
            if (expanded) {
                KaraokeSegmentedRow(
                    labels = KaraokePerformanceMode.entries.map { stringResource(karaokeModeLabel(it)) },
                    selectedIndex = mode.ordinal,
                    container = MaterialTheme.colorScheme.surfaceContainerHighest,
                    onSelect = { index -> onChange { it.switchedTo(KaraokePerformanceMode.entries[index], state.appliedTuning) } },
                    modifier = Modifier.padding(horizontal = 18.dp)
                )
                KaraokeModeDescription(mode, state.advice)
                KaraokeLiveStats(state)
                KaraokeReuseSwitch(state.settings.reuseResults) { reuse -> onChange { it.copy(reuseResults = reuse) } }
                if (mode == KaraokePerformanceMode.CUSTOM) {
                    KaraokeTuningSliders(state.settings.customTuning, state.advice?.maxThreads ?: 1) { tuning ->
                        onChange { it.copy(customTuning = tuning) }
                    }
                }
            }
        }
    }
}

// 切到自定义时从正在使用的参数开始调，不会突然跳到别的配置
private fun KaraokeSettings.switchedTo(mode: KaraokePerformanceMode, applied: KaraokeTuning): KaraokeSettings = when (mode) {
    performanceMode -> this
    KaraokePerformanceMode.CUSTOM -> copy(performanceMode = mode, customTuning = applied)
    else -> copy(performanceMode = mode)
}

@Composable
private fun KaraokePerformanceHeader(state: KaraokeUiState, expanded: Boolean, onToggle: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, NeriMotion.smooth(), label = "karaoke_expand")
    val tuning = state.appliedTuning
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(
                    if (expanded) CoreCommonR.string.karaoke_collapse else CoreCommonR.string.karaoke_expand
                ),
                onClick = onToggle
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.karaoke_performance) + " · " +
                    stringResource(karaokeModeLabel(state.settings.performanceMode)),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(
                    CoreCommonR.string.karaoke_tuning_summary,
                    tuning.threads, tuning.overlapPercent, tuning.cpuBudgetPercent
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { rotationZ = rotation }
        )
    }
}

@Composable
private fun KaraokeModeDescription(mode: KaraokePerformanceMode, advice: KaraokeDeviceAdvice?) {
    Column(
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = stringResource(karaokeModeDescription(mode)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (advice != null && mode != KaraokePerformanceMode.CUSTOM) {
            Text(
                text = stringResource(
                    CoreCommonR.string.karaoke_device_advice,
                    advice.chipset.ifBlank { stringResource(CoreCommonR.string.karaoke_device_unknown) },
                    formatKaraokeMemory(advice.totalMemoryMb)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun KaraokeLiveStats(state: KaraokeUiState) {
    val idle = stringResource(CoreCommonR.string.karaoke_stat_none)
    val speed = state.runtime.speedFactor
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        KaraokeStat(
            label = stringResource(CoreCommonR.string.karaoke_stat_speed),
            value = when {
                state.enabled && state.runtime.reused -> stringResource(CoreCommonR.string.karaoke_stat_reused)
                state.enabled && speed > 0f ->
                    stringResource(CoreCommonR.string.karaoke_stat_speed_value, formatKaraokeDecimal(speed))
                else -> idle
            },
            modifier = Modifier.weight(1f)
        )
        KaraokeStat(
            label = stringResource(CoreCommonR.string.karaoke_stat_buffer),
            value = if (state.enabled && (speed > 0f || state.runtime.reused)) {
                stringResource(
                    CoreCommonR.string.karaoke_stat_buffer_value,
                    formatKaraokeDecimal(state.runtime.bufferedSeconds)
                )
            } else {
                idle
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun KaraokeReuseSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch) {
                context.performHapticFeedback(HapticFeedbackEffect.Click)
                onChange(it)
            }
            .padding(start = 18.dp, end = 18.dp, bottom = 16.dp)
            .testTag("karaokeReuseSwitch"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(CoreCommonR.string.karaoke_reuse), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(CoreCommonR.string.karaoke_reuse_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        NeriSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun KaraokeStat(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun KaraokeTuningSliders(tuning: KaraokeTuning, maxThreads: Int, onChange: (KaraokeTuning) -> Unit) {
    val seconds = stringResource(CoreCommonR.string.karaoke_tuning_seconds)
    Column(
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (maxThreads > KARAOKE_THREADS_MIN) {
            KaraokeTuningSlider(
                title = stringResource(CoreCommonR.string.karaoke_tuning_threads),
                description = stringResource(CoreCommonR.string.karaoke_tuning_threads_desc),
                value = tuning.threads.coerceAtMost(maxThreads),
                range = KARAOKE_THREADS_MIN..maxThreads,
                format = Int::toString,
                onCommit = { onChange(tuning.copy(threads = it)) }
            )
        }
        KaraokeTuningSlider(
            title = stringResource(CoreCommonR.string.karaoke_tuning_overlap),
            description = stringResource(CoreCommonR.string.karaoke_tuning_overlap_desc),
            value = tuning.overlapPercent,
            range = KARAOKE_OVERLAP_PERCENT_MIN..KARAOKE_OVERLAP_PERCENT_MAX,
            format = { "$it%" },
            onCommit = { onChange(tuning.copy(overlapPercent = it)) }
        )
        KaraokeTuningSlider(
            title = stringResource(CoreCommonR.string.karaoke_tuning_lookahead),
            description = stringResource(CoreCommonR.string.karaoke_tuning_lookahead_desc),
            value = tuning.lookaheadSeconds,
            range = KARAOKE_LOOKAHEAD_SECONDS_MIN..KARAOKE_LOOKAHEAD_SECONDS_MAX,
            format = { seconds.format(it) },
            onCommit = { onChange(tuning.copy(lookaheadSeconds = it)) }
        )
        KaraokeTuningSlider(
            title = stringResource(CoreCommonR.string.karaoke_tuning_budget),
            description = stringResource(CoreCommonR.string.karaoke_tuning_budget_desc),
            value = tuning.cpuBudgetPercent,
            range = KARAOKE_CPU_BUDGET_PERCENT_MIN..KARAOKE_CPU_BUDGET_PERCENT_MAX,
            stepSize = 5,
            format = { "$it%" },
            onCommit = { onChange(tuning.copy(cpuBudgetPercent = it)) }
        )
    }
}

/** 拖动时只更新显示，松手才提交：参数变化会重新载入模型或重建缓冲 */
@Composable
private fun KaraokeTuningSlider(
    title: String,
    description: String,
    value: Int,
    range: IntRange,
    format: (Int) -> String,
    onCommit: (Int) -> Unit,
    stepSize: Int = 1
) {
    var dragged by remember(value) { mutableStateOf<Int?>(null) }
    val shown = dragged ?: value
    val track = range.first.toFloat()..range.last.toFloat()
    val onMove: (Float) -> Unit = { raw ->
        dragged = ((raw / stepSize).roundToInt() * stepSize).coerceIn(range)
    }
    val onRelease = { dragged?.takeIf { it != value }?.let(onCommit) ?: Unit }
    val semantics = Modifier.semantics {
        contentDescription = title
        stateDescription = format(shown)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                text = format(shown),
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (NeriDesign.isClean) {
            MiuixSettingsSlider(
                value = shown.toFloat(),
                onValueChange = onMove,
                modifier = semantics,
                valueRange = track,
                onValueChangeFinished = onRelease
            )
        } else {
            Slider(
                value = shown.toFloat(),
                onValueChange = onMove,
                modifier = semantics,
                valueRange = track,
                onValueChangeFinished = onRelease,
                colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            )
        }
    }
}
