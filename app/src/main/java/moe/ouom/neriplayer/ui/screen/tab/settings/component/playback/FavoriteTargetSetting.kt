package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

@Composable
internal fun PlaybackBehaviorSettingsIntro(
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_playback_section_behavior),
        description = stringResource(CoreCommonR.string.settings_playback_section_behavior_desc)
    )
    FavoriteTargetSetting(highlightTargetId, highlightPulse, onHighlightFinished)
}

@Composable
private fun FavoriteTargetSetting(
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<Int?>(null) }

    fun applyTarget(selected: FavoriteTarget) {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                sync.setTarget(selected)
                if (selected != FavoriteTarget.LOCAL) {
                    feedback = if (sync.refresh()) {
                        CoreCommonR.string.favorite_netease_sync_complete
                    } else {
                        CoreCommonR.string.favorite_netease_sync_failed
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.playback.favoriteTarget,
        trailingContent = { Text(stringResource(target.labelRes())) },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { showDialog = true }
    )
    if (showDialog) {
        MiuixSettingsDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(CoreCommonR.string.favorite_target_title)) },
            text = {
                ScrollableDialogColumn {
                    Text(stringResource(CoreCommonR.string.favorite_target_sync_description))
                    FavoriteTarget.entries.forEach { option ->
                        MiuixSettingsChoiceRow(
                            title = stringResource(option.labelRes()),
                            selected = target == option,
                            onClick = { applyTarget(option) },
                            enabled = !busy
                        )
                    }
                    val message = if (busy) CoreCommonR.string.favorite_netease_sync_in_progress else feedback
                    if (message != null) Text(stringResource(message))
                }
            },
            dismissButton = {
                if (target != FavoriteTarget.LOCAL) {
                    MiuixSettingsTextButton(
                        onClick = { applyTarget(target) },
                        enabled = !busy,
                        text = { Text(stringResource(CoreCommonR.string.favorite_netease_sync_now)) }
                    )
                }
            },
            confirmButton = {
                MiuixSettingsTextButton(
                    onClick = { showDialog = false },
                    text = { Text(stringResource(CoreCommonR.string.action_close)) }
                )
            }
        )
    }
}

private fun FavoriteTarget.labelRes(): Int = when (this) {
    FavoriteTarget.LOCAL -> CoreCommonR.string.favorite_target_local
    FavoriteTarget.NETEASE -> CoreCommonR.string.favorite_target_netease
    FavoriteTarget.BOTH -> CoreCommonR.string.favorite_target_both
}
