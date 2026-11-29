package moe.ouom.neriplayer.ui.screen.tab.settings.update

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 预览通道需要先确认风险；正式版可以直接切回 */
internal fun channelChangeNeedsWarning(current: AppUpdateChannel, requested: AppUpdateChannel): Boolean =
    requested != current && requested.isPreview

@Composable
internal fun AppUpdateChannelSetting(
    channel: AppUpdateChannel,
    onChannelChange: (AppUpdateChannel) -> Unit,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var pendingPreview by rememberSaveable { mutableStateOf<AppUpdateChannel?>(null) }

    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.appUpdate.updateChannel,
        supportingContent = { Text(stringResource(channel.labelRes())) },
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { picking = true }
    )

    if (picking) {
        MiuixSettingsDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(CoreCommonR.string.settings_app_update_channel)) },
            text = {
                ScrollableDialogColumn {
                    AppUpdateChannel.entries.forEach { option ->
                        MiuixSettingsChoiceRow(
                            title = stringResource(option.labelRes()),
                            subtitle = stringResource(option.descriptionRes()),
                            selected = option == channel,
                            onClick = {
                                picking = false
                                if (channelChangeNeedsWarning(channel, option)) {
                                    pendingPreview = option
                                } else if (option != channel) {
                                    onChannelChange(option)
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                MiuixSettingsTextButton(
                    onClick = { picking = false },
                    text = { Text(stringResource(CoreCommonR.string.action_close)) }
                )
            }
        )
    }

    pendingPreview?.let { preview ->
        val label = stringResource(preview.labelRes())
        MiuixSettingsDialog(
            onDismissRequest = { pendingPreview = null },
            icon = {
                Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            },
            title = { Text(stringResource(R.string.app_update_channel_warning_title, label)) },
            text = {
                ScrollableDialogColumn {
                    Text(stringResource(R.string.app_update_channel_warning_message))
                }
            },
            confirmButton = {
                MiuixSettingsButton(onClick = {
                    pendingPreview = null
                    onChannelChange(preview)
                }) {
                    Text(stringResource(R.string.app_update_channel_warning_confirm))
                }
            },
            dismissButton = {
                MiuixSettingsTextButton(
                    onClick = { pendingPreview = null },
                    text = { Text(stringResource(CoreCommonR.string.action_cancel)) }
                )
            }
        )
    }
}
