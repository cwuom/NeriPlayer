package moe.ouom.neriplayer.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 播放被 USB 独占拦下时的提示：检查设备后重试，或者关掉独占用系统输出接着播 */
@Composable
internal fun UsbExclusiveBlockedDialog(
    message: String,
    playing: Boolean,
    onContinueOnSystemOutput: () -> Unit,
    onDismiss: () -> Unit
) {
    // 弹窗开着时从通知栏等入口又放出了声音，这条提示就过时了
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(playing) { if (playing) currentOnDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.dialog_hint)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                Text(stringResource(CoreCommonR.string.player_usb_exclusive_blocked_hint))
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onContinueOnSystemOutput) {
                Text(stringResource(CoreCommonR.string.player_usb_exclusive_turn_off_and_play))
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

/** [scope] 要比弹窗活得久：弹窗一关就写设置，写完播放器才会真正切到系统输出 */
internal fun continueWithoutUsbExclusive(scope: CoroutineScope) {
    if (PlayerManager.resumeWhenUsbExclusiveDisableCompletes()) return
    // 独占已经从别处关好，设置不会再变，直接播放即可
    if (!PlayerManager.usbExclusivePlaybackEnabled) {
        PlayerManager.play()
        return
    }
    if (!PlayerManager.beginUsbExclusiveToggleTransitionFromUi(targetEnabled = false, resumePlayback = true)) return
    scope.launch { AppContainer.settingsRepo.setUsbExclusivePlayback(false) }
}
