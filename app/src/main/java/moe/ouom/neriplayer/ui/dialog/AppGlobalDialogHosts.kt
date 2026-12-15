package moe.ouom.neriplayer.ui.dialog

import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import androidx.compose.runtime.Composable

@Composable
internal fun AppTrafficRiskDialogHost(
    request: TrafficRiskDownloadRequest?,
    onConfirm: (TrafficRiskDownloadRequest) -> Unit,
    onDismiss: () -> Unit
) {
    trafficRiskDialogContent(request, onConfirm, onDismiss)()
}

private fun trafficRiskDialogContent(
    request: TrafficRiskDownloadRequest?,
    onConfirm: (TrafficRiskDownloadRequest) -> Unit,
    onDismiss: () -> Unit
): @Composable () -> Unit {
    if (request == null) return {}
    return {
        TrafficRiskDownloadDialog(
            request = request,
            onConfirm = { onConfirm(request) },
            onDismiss = onDismiss
        )
    }
}

@Composable
internal fun AppUsbBackgroundPermissionDialogHost(
    visible: Boolean,
    readBatteryOptimizationAllowed: () -> Boolean,
    onRequestBatteryOptimization: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onNeverShowAgain: () -> Unit,
    onDismiss: () -> Unit
) {
    if (visible) {
        UsbExclusiveBackgroundPermissionDialog(
            batteryOptimizationAllowed = readBatteryOptimizationAllowed(),
            onRequestBatteryOptimization = onRequestBatteryOptimization,
            onOpenAppSettings = onOpenAppSettings,
            onNeverShowAgain = onNeverShowAgain,
            onDismiss = onDismiss
        )
    }
}
