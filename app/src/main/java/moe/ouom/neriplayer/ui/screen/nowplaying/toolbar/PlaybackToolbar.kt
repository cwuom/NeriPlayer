package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import moe.ouom.neriplayer.ui.screen.nowplaying.PlaybackOutputIcon
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberAudioDeviceInfo
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberPlaybackRoomActive
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingToolbarElement
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.MicExternalOn
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeToolbarButton

internal val PlaybackToolbarItem.titleRes: Int
    get() = when (this) {
        PlaybackToolbarItem.QUEUE -> CoreCommonR.string.playlist_queue
        PlaybackToolbarItem.TIMER -> CoreCommonR.string.sleep_timer_title
        PlaybackToolbarItem.OUTPUT -> CoreCommonR.string.cd_audio_device
        PlaybackToolbarItem.KARAOKE -> CoreCommonR.string.karaoke_title
        PlaybackToolbarItem.ADD -> CoreCommonR.string.playlist_add_to
        PlaybackToolbarItem.SHARE -> CoreCommonR.string.toolbar_share_song
        PlaybackToolbarItem.LISTEN_TOGETHER -> CoreCommonR.string.listen_together_title
    }

internal val PlaybackToolbarItem.icon: ImageVector
    get() = when (this) {
        PlaybackToolbarItem.QUEUE -> Icons.AutoMirrored.Outlined.QueueMusic
        PlaybackToolbarItem.TIMER -> Icons.Outlined.Timer
        PlaybackToolbarItem.OUTPUT -> Icons.AutoMirrored.Outlined.VolumeUp
        PlaybackToolbarItem.KARAOKE -> Icons.Outlined.MicExternalOn
        PlaybackToolbarItem.ADD -> Icons.AutoMirrored.Outlined.PlaylistAdd
        PlaybackToolbarItem.SHARE -> Icons.Outlined.Share
        PlaybackToolbarItem.LISTEN_TOGETHER -> Icons.Outlined.Headphones
    }

internal class PlaybackToolbarActions(
    val items: List<PlaybackToolbarItem>,
    val enabled: Boolean,
    val sleepTimerActive: Boolean,
    val onQueue: () -> Unit,
    val onSleepTimer: () -> Unit,
    val onVolume: () -> Unit,
    val onAddToPlaylist: () -> Unit,
    val onShare: () -> Unit,
    val onListenTogether: () -> Unit,
    val onHiddenKaraokePanel: () -> Unit
) {
    fun action(item: PlaybackToolbarItem): () -> Unit = when (item) {
        PlaybackToolbarItem.QUEUE -> onQueue
        PlaybackToolbarItem.TIMER -> onSleepTimer
        PlaybackToolbarItem.OUTPUT -> onVolume
        PlaybackToolbarItem.ADD -> onAddToPlaylist
        PlaybackToolbarItem.SHARE -> onShare
        PlaybackToolbarItem.LISTEN_TOGETHER -> onListenTogether
        PlaybackToolbarItem.KARAOKE -> onHiddenKaraokePanel
    }
}

// 面板由播放页持有。关闭「更多」后，隐藏的卡拉 OK 按钮会离开组合。
@Composable
internal fun rememberHiddenKaraokePanel(): () -> Unit {
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) {
        Karaoke.controllerOrNull()?.let { controller ->
            val state by controller.state.collectAsStateWithLifecycle()
            KaraokeSheet(controller, state) { open = false }
        }
    }
    return { open = true }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun HiddenPlaybackToolbar(actions: PlaybackToolbarActions, dismiss: (() -> Unit) -> Unit) {
    val hidden = PlaybackToolbarItem.defaults - actions.items.toSet()
    if (hidden.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PlaybackToolbarButtons(
            actions, 24.dp, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onSurface,
            items = hidden, dismiss = dismiss
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun RowScope.PlaybackToolbarButtons(
    actions: PlaybackToolbarActions,
    iconSize: Dp,
    activeColor: Color,
    normalColor: Color,
    equalWidth: Boolean = false,
    sharedScope: SharedTransitionScope? = null,
    visibility: AnimatedVisibilityScope? = null,
    items: List<PlaybackToolbarItem> = actions.items,
    dismiss: ((() -> Unit) -> Unit)? = null
) {
    val slot = if (equalWidth) Modifier.weight(1f) else Modifier
    items.forEach { item ->
        key(item) {
            val modifier = slot.nowPlayingToolbarElement("btn_" + item.id, sharedScope, visibility)
            val click = actions.action(item)
            if (item == PlaybackToolbarItem.KARAOKE) {
                KaraokeToolbarButton(
                    iconSize, activeColor, normalColor, modifier, actions.enabled,
                    onOpenPanel = dismiss?.let { close -> { close(click) } }
                )
            } else {
                HapticIconButton(
                    onClick = { if (dismiss == null) click() else dismiss(click) },
                    modifier = modifier,
                    enabled = actions.enabled
                ) {
                    PlaybackToolbarIcon(item, iconSize, actions.sleepTimerActive, activeColor, normalColor)
                }
            }
        }
    }
}

@Composable
private fun PlaybackToolbarIcon(
    item: PlaybackToolbarItem,
    size: Dp,
    timerActive: Boolean,
    activeColor: Color,
    normalColor: Color
) {
    if (item == PlaybackToolbarItem.OUTPUT) {
        val cast by DlnaCastManager.castStateFlow.collectAsStateWithLifecycle()
        PlaybackOutputIcon(
            roomActive = rememberPlaybackRoomActive(),
            device = rememberAudioDeviceInfo(),
            modifier = Modifier.size(size),
            tint = if (cast.isCastingActive) activeColor else normalColor
        )
    } else {
        val running = item == PlaybackToolbarItem.TIMER && timerActive
        Icon(
            item.icon,
            stringResource(
                when {
                    running -> CoreCommonR.string.sleep_timer_running
                    item == PlaybackToolbarItem.TIMER -> CoreCommonR.string.sleep_timer_short
                    else -> item.titleRes
                }
            ),
            Modifier.size(size),
            tint = if (running) activeColor else normalColor
        )
    }
}
