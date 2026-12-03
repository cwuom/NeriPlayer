package moe.ouom.neriplayer.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveLoudPlaybackRisk
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveLoudnessPeakSource
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveOutputDeviceClass
import moe.ouom.neriplayer.core.player.usb.confirmation.UsbExclusiveLoudPlaybackConfirmation
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherInvite
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.R as AppR

/** 播放提示弹窗的附加操作，只在提示内容与当前一起听或投屏状态匹配时出现 */
internal sealed interface PlaybackHintDismissAction {
    data object LeaveListenTogetherRoom : PlaybackHintDismissAction

    data class AllowDlnaLossy(
        val deviceUdn: String,
        val songKey: String?
    ) : PlaybackHintDismissAction
}

@Composable
internal fun UsbExclusiveLoudPlaybackDialog(confirmation: UsbExclusiveLoudPlaybackConfirmation) {
    val rawDeviceName = confirmation.deviceName
        .takeIf(String::isNotBlank)
        ?: stringResource(CoreCommonR.string.player_loud_volume_device_unknown)
    val deviceLabel = when (confirmation.deviceClass) {
        UsbExclusiveOutputDeviceClass.Uac1 -> stringResource(
            CoreCommonR.string.player_loud_volume_device_uac1,
            rawDeviceName
        )

        UsbExclusiveOutputDeviceClass.Uac2 -> stringResource(
            CoreCommonR.string.player_loud_volume_device_uac2,
            rawDeviceName
        )

        UsbExclusiveOutputDeviceClass.Unknown -> stringResource(
            CoreCommonR.string.player_loud_volume_device_unknown_usb,
            rawDeviceName
        )
    }
    val riskLabel = when (confirmation.risk) {
        UsbExclusiveLoudPlaybackRisk.Elevated -> stringResource(
            CoreCommonR.string.player_loud_volume_risk_elevated
        )

        UsbExclusiveLoudPlaybackRisk.High -> stringResource(
            CoreCommonR.string.player_loud_volume_risk_high
        )

        UsbExclusiveLoudPlaybackRisk.Critical -> stringResource(
            CoreCommonR.string.player_loud_volume_risk_critical
        )

        UsbExclusiveLoudPlaybackRisk.None -> stringResource(
            CoreCommonR.string.player_loud_volume_risk_elevated
        )
    }
    val warningMessage = when (confirmation.peakSource) {
        UsbExclusiveLoudnessPeakSource.RecentSample -> stringResource(
            CoreCommonR.string.player_loud_volume_warning_message_observed,
            deviceLabel,
            confirmation.systemVolumePercent,
            confirmation.estimatedPeakDbfs,
            confirmation.riskThresholdDbfs,
            riskLabel
        )

        UsbExclusiveLoudnessPeakSource.VolumeCeiling -> stringResource(
            CoreCommonR.string.player_loud_volume_warning_message_ceiling,
            deviceLabel,
            confirmation.systemVolumePercent,
            confirmation.estimatedPeakDbfs,
            confirmation.riskThresholdDbfs,
            riskLabel
        )
    }
    AlertDialog(
        onDismissRequest = {
            PlayerManager.cancelUsbExclusiveLoudPlayback(
                confirmation.id
            )
        },
        title = {
            Text(
                stringResource(
                    CoreCommonR.string.player_loud_volume_warning_title
                )
            )
        },
        text = {
            ScrollableDialogColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(warningMessage)
                Text(
                    stringResource(
                        CoreCommonR.string.player_loud_volume_warning_calibration
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            HapticTextButton(
                onClick = {
                    PlayerManager.confirmUsbExclusiveLoudPlayback(
                        confirmation.id
                    )
                }
            ) {
                Text(stringResource(CoreCommonR.string.player_continue))
            }
        },
        dismissButton = {
            HapticTextButton(
                onClick = {
                    PlayerManager.cancelUsbExclusiveLoudPlayback(
                        confirmation.id
                    )
                }
            ) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun PlaybackHintDialog(
    message: String,
    dismissAction: PlaybackHintDismissAction?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.dialog_hint)) },
        text = { ScrollableDialogColumn { Text(message) } },
        confirmButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        },
        dismissButton = when (dismissAction) {
            PlaybackHintDismissAction.LeaveListenTogetherRoom -> {
                {
                    HapticTextButton(
                        onClick = {
                            AppContainer.listenTogetherSessionManager.leaveRoom()
                            onDismiss()
                        }
                    ) {
                        Text(stringResource(CoreCommonR.string.listen_together_leave_room))
                    }
                }
            }
            is PlaybackHintDismissAction.AllowDlnaLossy -> {
                {
                    HapticTextButton(
                        onClick = {
                            DlnaCastManager.disableStrictLosslessAndRetryCurrent(
                                expectedDeviceUdn = dismissAction.deviceUdn,
                                expectedSongKey = dismissAction.songKey
                            )
                            onDismiss()
                        }
                    ) {
                        Text(stringResource(CoreCommonR.string.dlna_allow_lossy_and_retry))
                    }
                }
            }
            null -> null
        }
    )
}

@Composable
internal fun ListenTogetherInviteDialog(
    invite: ListenTogetherInvite,
    joining: Boolean,
    onJoin: () -> Unit,
    onCancel: () -> Unit
) {
    val inviterNickname = invite.inviterNickname
    AlertDialog(
        onDismissRequest = {
            if (!joining) {
                onCancel()
            }
        },
        title = { Text(stringResource(CoreCommonR.string.listen_together_join_invite_title)) },
        text = {
            Text(
                if (!inviterNickname.isNullOrBlank()) {
                    stringResource(
                        CoreCommonR.string.listen_together_join_invite_message_with_inviter,
                        inviterNickname,
                        invite.roomId
                    )
                } else {
                    stringResource(
                        CoreCommonR.string.listen_together_join_invite_message,
                        invite.roomId
                    )
                }
            )
        },
        confirmButton = {
            HapticTextButton(
                onClick = onJoin,
                enabled = !joining
            ) {
                Text(
                    if (joining) {
                        stringResource(CoreCommonR.string.listen_together_joining_room)
                    } else {
                        stringResource(CoreCommonR.string.listen_together_join_room)
                    }
                )
            }
        },
        dismissButton = {
            HapticTextButton(
                onClick = onCancel,
                enabled = !joining
            ) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun AppErrorDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { ScrollableDialogColumn { Text(message) } },
        confirmButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        }
    )
}
