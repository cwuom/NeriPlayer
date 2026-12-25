package moe.ouom.neriplayer.ui.screen.nowplaying.sound

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingAudioOutput
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal enum class NoSoundHelp { OFFER, ALREADY_ON, NO_EFFECT }

/** 这些格式一直由内置 FFmpeg 解码，换成兼容播放也是同一个解码器 */
private val AlwaysDecodedByApp = setOf("FLAC", "ALAC", "APE")

internal fun noSoundHelp(compatiblePlayback: Boolean, casting: Boolean, codecLabel: String?): NoSoundHelp = when {
    compatiblePlayback -> NoSoundHelp.ALREADY_ON
    // 投送时由远端设备解码，本机换解码器没有用
    casting || codecLabel?.uppercase() in AlwaysDecodedByApp -> NoSoundHelp.NO_EFFECT
    else -> NoSoundHelp.OFFER
}

/** 只是没有声音、进度照走时应用自己发现不了，所以让用户主动换成应用解码 */
@Composable
internal fun NoSoundAction(audioInfo: PlaybackAudioInfo?) {
    val repo = AppContainer.settingsRepo
    val setting = AutoSettingsSchema.playback.compatiblePlaybackEnabled
    val compatible by remember(repo) { repo.settingFlow(setting) }.collectAsStateWithLifecycle(setting.defaultValue)
    val casting = rememberNowPlayingAudioOutput().isCastingActive
    val scope = rememberStorageSafeScope()
    var showDialog by remember { mutableStateOf(false) }
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.no_sound_title),
        icon = Icons.AutoMirrored.Outlined.VolumeOff,
        onClick = { showDialog = true }
    )
    if (!showDialog) return
    NoSoundDialog(
        // 点下按钮后开关马上就变，弹窗收起前不能跟着换一套文字
        help = remember { noSoundHelp(compatible, casting, audioInfo?.codecLabel) },
        onCompatiblePlaybackChange = { enabled -> scope.launch { repo.setSetting(setting, enabled) } },
        onDismiss = { showDialog = false }
    )
}

@Composable
internal fun NoSoundDialog(
    help: NoSoundHelp,
    onCompatiblePlaybackChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val message = when (help) {
        NoSoundHelp.OFFER -> CoreCommonR.string.no_sound_offer
        NoSoundHelp.ALREADY_ON -> CoreCommonR.string.no_sound_already_on
        NoSoundHelp.NO_EFFECT -> CoreCommonR.string.no_sound_no_effect
    }
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.no_sound_title)) },
        text = { ScrollableDialogColumn { Text(stringResource(message)) } },
        confirmButton = {
            if (help == NoSoundHelp.OFFER) {
                DialogButton(CoreCommonR.string.no_sound_try) {
                    onCompatiblePlaybackChange(true)
                    onDismiss()
                }
            } else {
                DialogButton(CoreCommonR.string.action_ok, onDismiss)
            }
        },
        dismissButton = when (help) {
            NoSoundHelp.OFFER -> {
                { DialogButton(CoreCommonR.string.action_cancel, onDismiss) }
            }
            NoSoundHelp.ALREADY_ON -> {
                {
                    DialogButton(CoreCommonR.string.no_sound_turn_off) {
                        onCompatiblePlaybackChange(false)
                        onDismiss()
                    }
                }
            }
            NoSoundHelp.NO_EFFECT -> null
        }
    )
}

@Composable
private fun DialogButton(labelRes: Int, onClick: () -> Unit) {
    HapticTextButton(onClick = onClick) { Text(stringResource(labelRes)) }
}
