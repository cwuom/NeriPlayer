package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicExternalOn
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.karaoke.KaraokeController
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_UNITY
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.component.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.common.R as CoreCommonR

private val AnyFile = arrayOf("*/*")

/** 卡拉 OK 的调节面板：总开关、两路响度、占用调控和模型管理 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KaraokeSheet(controller: KaraokeController, state: KaraokeUiState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Karaoke.importFrom(context, uris)
    }
    // 打开面板时顺便看看有没有新模型；已有清单时连不上网也不提示
    LaunchedEffect(Unit) { controller.refreshCatalog() }
    val actions = KaraokeModelActions(
        onDownload = { controller.install(thenEnable = !state.ready) },
        onCancel = controller::cancelInstall,
        onImport = { importer.launch(AnyFile) },
        onSelect = { id -> controller.updateSettings { it.copy(preferredModelId = id) } },
        onDelete = controller::deleteModel
    )
    val npuActions = KaraokeNpuActions(controller::installNpu, controller::cancelInstall, controller::retryNpu)
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bottomSheetScrollGuard()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("karaokeSheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            KaraokeHero(state) { controller.setEnabled(it) }
            if (state.ready) {
                KaraokeMixer(state, controller::updateSettings)
                KaraokePerformanceCard(state, controller::updateSettings, npuActions)
                KaraokeModelsCard(state, actions)
            } else {
                KaraokeSetupCard(
                    state = state,
                    actions = actions,
                    onSelectCompute = { compute -> controller.updateSettings { it.copy(compute = compute) } },
                    onRetryNpu = controller::retryNpu
                )
            }
        }
    }
}

@Composable
private fun KaraokeHero(state: KaraokeUiState, onEnabledChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val badge by animateColorAsState(
        if (state.enabled) colors.primary else colors.surfaceContainerHighest, label = "karaoke_badge"
    )
    val badgeContent by animateColorAsState(
        if (state.enabled) colors.onPrimary else colors.onSurfaceVariant, label = "karaoke_badge_content"
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(Modifier.size(52.dp).background(badge, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MicExternalOn, contentDescription = null, tint = badgeContent, modifier = Modifier.size(26.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.karaoke_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }
            )
            // 拖动响度时只换数字，不重播切换动画
            AnimatedContent(
                targetState = karaokeStatusText(state),
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "karaoke_status",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            ) { shown ->
                Text(
                    text = if (shown == CoreCommonR.string.karaoke_status_mix) {
                        stringResource(
                            shown,
                            formatKaraokeLevel(state.settings.vocalLevel),
                            formatKaraokeLevel(state.settings.accompanimentLevel)
                        )
                    } else {
                        stringResource(shown)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
        NeriSwitch(
            checked = state.enabled,
            onCheckedChange = {
                context.performHapticFeedback(HapticFeedbackEffect.Click)
                onEnabledChange(it)
            },
            // NPU 中途用不了、又没有 CPU 版时模型不再可用，但仍要能关掉
            enabled = (state.ready || state.enabled) && state.advice?.supported != false
        )
    }
}

@Composable
private fun KaraokeMixer(state: KaraokeUiState, onChange: ((KaraokeSettings) -> KaraokeSettings) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KaraokeLevelBar(
            label = stringResource(CoreCommonR.string.karaoke_vocals),
            icon = Icons.Outlined.RecordVoiceOver,
            level = state.settings.vocalLevel,
            accent = colors.primary,
            onAccent = colors.onPrimary,
            onLevelChange = { level -> onChange { it.copy(vocalLevel = level) } },
            enabled = state.enabled
        )
        KaraokeLevelBar(
            label = stringResource(CoreCommonR.string.karaoke_accompaniment),
            icon = Icons.Outlined.MusicNote,
            level = state.settings.accompanimentLevel,
            accent = colors.tertiary,
            onAccent = colors.onTertiary,
            onLevelChange = { level -> onChange { it.copy(accompanimentLevel = level) } },
            enabled = state.enabled
        )
        KaraokePresets(state, onChange)
    }
}

@Composable
private fun KaraokePresets(state: KaraokeUiState, onChange: ((KaraokeSettings) -> KaraokeSettings) -> Unit) {
    val presets = KaraokeMixPreset.entries
    KaraokeSegmentedRow(
        labels = presets.map { stringResource(karaokePresetLabel(it)) } +
            stringResource(CoreCommonR.string.karaoke_preset_original),
        selectedIndex = if (state.settings.isOriginalMix) presets.size else presets.indexOfFirst { it.matches(state.settings) },
        container = MaterialTheme.colorScheme.surfaceContainerHigh,
        onSelect = { index ->
            onChange { settings ->
                presets.getOrNull(index)?.applyTo(settings)
                    ?: settings.copy(vocalLevel = KARAOKE_LEVEL_UNITY, accompanimentLevel = KARAOKE_LEVEL_UNITY)
            }
        },
        enabled = state.enabled
    )
}

/** 面板里各分区共用的卡片底 */
@Composable
internal fun KaraokeCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().animateContentSize(),
        shape = NeriDesign.tokens.groupShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = content
    )
}
