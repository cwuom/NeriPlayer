package moe.ouom.neriplayer.ui.dialog

import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EnergySavingsLeaf
import androidx.compose.material.icons.outlined.Settings
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.component.overlay.SheetActionRow
import moe.ouom.neriplayer.ui.component.overlay.DialogCard
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.R as AppR

internal fun trafficRiskNetworkLabelResource(networkType: TrafficNetworkType): Int = when (networkType) {
    TrafficNetworkType.ROAMING -> CoreCommonR.string.traffic_risk_network_roaming
    TrafficNetworkType.MOBILE -> CoreCommonR.string.traffic_risk_network_mobile
    TrafficNetworkType.WIFI -> CoreCommonR.string.traffic_risk_network_wifi
}

internal fun formatTrafficRiskDownloadMessage(
    request: TrafficRiskDownloadRequest,
    networkLabel: String,
    singleMessage: (networkLabel: String, songName: String) -> String,
    batchMessage: (songCount: Int, networkLabel: String) -> String
): String = if (request.songCount <= 1) {
    singleMessage(networkLabel, request.songs.firstOrNull()?.displayName().orEmpty())
} else {
    batchMessage(request.songCount, networkLabel)
}

@Composable
private fun trafficRiskDownloadMessage(
    request: TrafficRiskDownloadRequest,
    networkLabel: String
): String {
    val resources = LocalResources.current
    return formatTrafficRiskDownloadMessage(
        request = request,
        networkLabel = networkLabel,
        singleMessage = { network, songName ->
            resources.getString(CoreCommonR.string.traffic_risk_download_single_message, network, songName)
        },
        batchMessage = { count, network ->
            resources.getQuantityString(
                AppR.plurals.traffic_risk_download_batch_message, count, network, count
            )
        }
    )
}

@Composable
internal fun TrafficRiskDownloadDialog(
    request: TrafficRiskDownloadRequest,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val networkLabel = stringResource(trafficRiskNetworkLabelResource(request.networkType))
    val message = trafficRiskDownloadMessage(request, networkLabel)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.traffic_risk_download_title)) },
        text = { DialogMessage(message) },
        confirmButton = {
            HapticTextButton(onClick = onConfirm) {
                Text(stringResource(CoreCommonR.string.traffic_risk_download_confirm))
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun MobileDataDownloadInterruptionDialog(
    request: MobileDataDownloadInterruptionRequest,
    onContinue: () -> Unit,
    onWaitWifi: () -> Unit,
    onCancelAll: () -> Unit
) {
    val networkLabel = stringResource(trafficRiskNetworkLabelResource(request.networkType))

    AlertDialog(
        onDismissRequest = onWaitWifi,
        title = { Text(stringResource(CoreCommonR.string.mobile_data_download_interruption_title)) },
        text = {
            DialogMessage(
                pluralStringResource(
                    AppR.plurals.mobile_data_download_interruption_message,
                    request.taskCount,
                    networkLabel,
                    request.taskCount
                )
            )
        },
        // 直接关掉弹窗也是等待 Wi-Fi，突出显示的按钮和它保持一致
        confirmButton = {
            HapticTextButton(onClick = onWaitWifi) {
                Text(stringResource(CoreCommonR.string.mobile_data_download_wait_wifi))
            }
        },
        neutralButton = {
            HapticTextButton(onClick = onContinue) {
                Text(stringResource(CoreCommonR.string.traffic_risk_download_confirm))
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onCancelAll) {
                Text(
                    stringResource(CoreCommonR.string.mobile_data_download_cancel_all),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    )
}

@Composable
internal fun UsbExclusiveBackgroundPermissionDialog(
    batteryOptimizationAllowed: Boolean,
    onRequestBatteryOptimization: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onNeverShowAgain: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_title))
        },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_desc))
                DialogCard {
                    if (!batteryOptimizationAllowed) {
                        SheetActionRow(
                            title = stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_battery),
                            icon = Icons.Outlined.EnergySavingsLeaf,
                            onClick = onRequestBatteryOptimization
                        )
                    }
                    SheetActionRow(
                        title = stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_app_settings),
                        icon = Icons.Outlined.Settings,
                        onClick = onOpenAppSettings
                    )
                }
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_later))
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onNeverShowAgain) {
                Text(stringResource(CoreCommonR.string.settings_usb_exclusive_background_permission_never))
            }
        }
    )
}
