package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import android.content.res.Resources
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSyncResult
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** [hideUnusedNetease] 为 true 时，没有把收藏同步到网易云就不显示这一项 */
@Composable
internal fun FavoriteTargetSetting(hideUnusedNetease: Boolean = false) {
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    val neteaseAccountCount by remember { AppContainer.neteaseCookieRepo.accountsFlow.map { it.size } }
        .collectAsStateWithLifecycle(initialValue = 0)
    val scope = rememberStorageSafeScope()
    var showDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<NeteaseFavoriteSyncResult?>(null) }

    if (hideUnusedNetease && target == FavoriteTarget.LOCAL) return

    fun applyTarget(selected: FavoriteTarget) {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                sync.setTarget(selected)
                if (selected != FavoriteTarget.LOCAL) feedback = sync.refresh(retrySkipped = true)
            } finally {
                busy = false
            }
        }
    }

    fun syncToAllAccounts() {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                feedback = sync.refreshAll(retrySkipped = true)
            } finally {
                busy = false
            }
        }
    }

    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.playback.favoriteTarget,
        trailingContent = { Text(stringResource(target.labelRes())) },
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
                    if (neteaseAccountCount > 1 && target != FavoriteTarget.LOCAL) {
                        MiuixSettingsChoiceRow(
                            title = stringResource(CoreCommonR.string.favorite_target_all_accounts),
                            selected = false,
                            onClick = { syncToAllAccounts() },
                            enabled = !busy
                        )
                    }
                    if (busy) Text(stringResource(CoreCommonR.string.favorite_netease_sync_in_progress))
                    else feedback?.let { Text(it.message(LocalResources.current)) }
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

internal fun NeteaseFavoriteSyncResult.message(resources: Resources): String = when (this) {
    NeteaseFavoriteSyncResult.Failed -> resources.getString(CoreCommonR.string.favorite_netease_sync_failed)
    is NeteaseFavoriteSyncResult.Synced -> listOfNotNull(
        resources.getString(CoreCommonR.string.favorite_netease_sync_complete).takeIf { pending == 0 },
        if (skipped > 0) resources.getQuantityString(CoreCommonR.plurals.favorite_netease_sync_skipped, skipped, skipped) else null,
        reason?.let { resources.getString(CoreCommonR.string.favorite_netease_sync_reason, it) },
        if (pending > 0) resources.getQuantityString(CoreCommonR.plurals.favorite_netease_sync_pending, pending, pending) else null
    ).joinToString("\n")
}

internal fun FavoriteTarget.labelRes(): Int = when (this) {
    FavoriteTarget.LOCAL -> CoreCommonR.string.favorite_target_local
    FavoriteTarget.NETEASE -> CoreCommonR.string.favorite_target_netease
    FavoriteTarget.BOTH -> CoreCommonR.string.favorite_target_both
}
