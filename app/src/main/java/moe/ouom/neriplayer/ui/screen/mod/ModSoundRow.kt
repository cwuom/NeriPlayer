package moe.ouom.neriplayer.ui.screen.mod

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.Locale
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.mod.sound.ModSoundStatus

private const val REFRESH_MILLIS = 1_000L

/** 这个模组的声音处理有没有在起作用。只在页面看得见时每秒问一次 */
@Composable
internal fun ModSoundRow(modId: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sound = AppContainer.mods.manager.sound
    val status by produceState(ModSoundStatus(AudioChainReason.IDLE.id), modId, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = sound.status(modId)
                delay(REFRESH_MILLIS)
            }
        }
    }
    ModSoundRow(status)
}

@Composable
internal fun ModSoundRow(status: ModSoundStatus) = ModRow(
    title = stringResource(CoreCommonR.string.mod_sound_title),
    description = stringResource(modSoundText(status.reason), modSoundLoad(status.cpuPercent)),
    leading = { ModIconTile(Icons.Outlined.GraphicEq) }
)

/** [reason] 为空表示正在起作用 */
@StringRes
internal fun modSoundText(reason: String?): Int = SOUND_TEXTS[reason] ?: CoreCommonR.string.mod_sound_unavailable

internal fun modSoundLoad(percent: Float): String = String.format(Locale.ROOT, "%.1f", percent)

private val SOUND_TEXTS = mapOf(
    null to CoreCommonR.string.mod_sound_active,
    "permission" to CoreCommonR.string.mod_sound_permission,
    "full" to CoreCommonR.string.mod_sound_full,
    AudioChainReason.NONE.id to CoreCommonR.string.mod_sound_idle,
    AudioChainReason.IDLE.id to CoreCommonR.string.mod_sound_idle,
    AudioChainReason.STARTING.id to CoreCommonR.string.mod_sound_offload,
    AudioChainReason.OFFLOAD.id to CoreCommonR.string.mod_sound_offload,
    AudioChainReason.USB.id to CoreCommonR.string.mod_sound_usb,
    AudioChainReason.CAST.id to CoreCommonR.string.mod_sound_cast,
    AudioChainReason.FORMAT.id to CoreCommonR.string.mod_sound_format,
    AudioChainReason.OVERLOAD.id to CoreCommonR.string.mod_sound_overload,
    AudioChainReason.UNAVAILABLE.id to CoreCommonR.string.mod_sound_unavailable
)
