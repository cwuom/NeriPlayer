package moe.ouom.neriplayer.activity

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 允许同时播放时，别的应用也出声了：可以照旧一起响，也可以当场关掉，只留音乐 */
@Composable
internal fun MixedPlaybackNoticeDialog(onTurnOff: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.player_mixed_playback_notice_title)) },
        text = { ScrollableDialogColumn { Text(stringResource(CoreCommonR.string.player_mixed_playback_notice_message)) } },
        confirmButton = {
            HapticTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_ok)) }
        },
        dismissButton = {
            HapticTextButton(onClick = onTurnOff) {
                Text(stringResource(CoreCommonR.string.player_mixed_playback_turn_off))
            }
        }
    )
}
