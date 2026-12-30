package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingModes
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingShuffleMode
import moe.ouom.neriplayer.ui.screen.nowplaying.ShuffleModeStep
import moe.ouom.neriplayer.ui.screen.nowplaying.planShuffleModeSteps
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberPlaybackRoomActive
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingShuffleMode
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.icon

/** 「经典唱片」样式把随机和循环两个按键合成一个，点一下换到下一种 */
internal enum class VinylPlayMode(val repeatMode: Int, val shuffle: NowPlayingShuffleMode, val labelRes: Int) {
    LIST(Player.REPEAT_MODE_ALL, NowPlayingShuffleMode.OFF, CoreCommonR.string.playlist_mode_repeat_all),
    ONE(Player.REPEAT_MODE_ONE, NowPlayingShuffleMode.OFF, CoreCommonR.string.playlist_mode_repeat_one),
    SHUFFLE(Player.REPEAT_MODE_ALL, NowPlayingShuffleMode.SHUFFLE, CoreCommonR.string.player_shuffle),
    HEARTBEAT(Player.REPEAT_MODE_ALL, NowPlayingShuffleMode.HEARTBEAT, CoreCommonR.string.heartbeat_mode_content_description),

    /** 从头放到尾，放完就停 */
    ORDER(Player.REPEAT_MODE_OFF, NowPlayingShuffleMode.OFF, CoreCommonR.string.player_mode_in_order)
}

/** 单曲循环和随机、心动同时开着时，听到的一直是同一首，所以算单曲循环 */
internal fun vinylPlayMode(modes: NowPlayingModes): VinylPlayMode {
    val shuffle = resolveNowPlayingShuffleMode(modes.shuffleEnabled, modes.heartbeatEnabled, modes.heartbeatAvailable)
    return when {
        modes.repeatMode == Player.REPEAT_MODE_ONE -> VinylPlayMode.ONE
        shuffle == NowPlayingShuffleMode.HEARTBEAT -> VinylPlayMode.HEARTBEAT
        shuffle == NowPlayingShuffleMode.SHUFFLE -> VinylPlayMode.SHUFFLE
        modes.repeatMode == Player.REPEAT_MODE_ALL -> VinylPlayMode.LIST
        else -> VinylPlayMode.ORDER
    }
}

/** 心动模式只有登录了网易云、放的又是网易云的歌时才轮得到 */
internal fun nextVinylPlayMode(current: VinylPlayMode, heartbeatAvailable: Boolean): VinylPlayMode {
    val offered = VinylPlayMode.entries.filter { heartbeatAvailable || it != VinylPlayMode.HEARTBEAT }
    return offered[(offered.indexOf(current) + 1) % offered.size]
}

/**
 * 只改和现在不一样的。心动最先关、最后开，原因见 [planShuffleModeSteps]；随机和循环一起换，房间不会停在两者之间
 *
 * 在房间里（[inRoom]）随机和循环总是一起说清楚：别人可能刚改过另一样，只说一半就会拼出一种谁也没选的模式
 */
internal fun NowPlayingPlaybackSource.applyVinylPlayMode(target: VinylPlayMode, modes: NowPlayingModes, inRoom: Boolean = false) {
    val steps = planShuffleModeSteps(target.shuffle, modes.shuffleEnabled, modes.heartbeatEnabled)
    val heartbeat = steps.firstNotNullOfOrNull { it as? ShuffleModeStep.Heartbeat }?.enabled
    val shuffle = steps.firstNotNullOfOrNull { it as? ShuffleModeStep.Shuffle }?.enabled
    val repeat = target.repeatMode.takeIf { it != modes.repeatMode }
    if (heartbeat == false) setHeartbeatEnabled(false)
    if (repeat != null || shuffle != null) {
        if (inRoom) setModes(target.repeatMode, target.shuffle == NowPlayingShuffleMode.SHUFFLE) else setModes(repeat, shuffle)
    }
    if (heartbeat == true) setHeartbeatEnabled(true)
}

/** 图标和朗读都说现在是哪一种。哪一种都算正常，所以不用强调色 */
@Composable
internal fun VinylPlayModeButton(
    playbackSource: NowPlayingPlaybackSource,
    modes: NowPlayingModes,
    buttonSize: Dp,
    iconSize: Dp,
    roomActive: Boolean = rememberPlaybackRoomActive()
) {
    val mode = vinylPlayMode(modes)
    val state = stringResource(mode.labelRes)
    // 房间里开不了心动模式，轮到它会被拒绝，后面的顺序播放就再也选不到
    val heartbeatOffered = modes.heartbeatAvailable && !roomActive
    HapticIconButton(
        onClick = { playbackSource.applyVinylPlayMode(nextVinylPlayMode(mode, heartbeatOffered), modes, roomActive) },
        modifier = Modifier.size(buttonSize).testTag("nowPlayingPlayModeButton").semantics { stateDescription = state }
    ) {
        val name = stringResource(CoreCommonR.string.player_mode)
        Crossfade(mode, label = "vinyl_play_mode") { shown -> VinylKeyIcon(shown.painter(), name, iconSize) }
    }
}

@Composable
private fun VinylPlayMode.painter(): Painter = when (this) {
    VinylPlayMode.LIST -> rememberVectorPainter(Icons.Outlined.Repeat)
    VinylPlayMode.ONE -> rememberVectorPainter(Icons.Outlined.RepeatOne)
    VinylPlayMode.SHUFFLE -> rememberVectorPainter(Icons.Outlined.Shuffle)
    VinylPlayMode.HEARTBEAT -> painterResource(CoreCommonR.drawable.ic_heartbeat_pulse_24)
    VinylPlayMode.ORDER -> rememberVectorPainter(InOrderIcon)
}

/** 随机图标的两支箭头不交叉，就是按顺序放。粗细和箭头大小同循环图标 */
private val InOrderIcon: ImageVector by lazy {
    materialIcon("NowPlaying.InOrder", autoMirror = true) {
        materialPath {
            listOf(3f, 13f).forEach { top ->
                moveTo(3f, top + 3f)
                horizontalLineToRelative(14f)
                verticalLineToRelative(-3f)
                lineToRelative(4f, 4f)
                lineToRelative(-4f, 4f)
                verticalLineToRelative(-3f)
                horizontalLineToRelative(-14f)
                close()
            }
        }
    }
}

/** 播放列表，占循环键原来的位置 */
@Composable
internal fun VinylQueueButton(buttonSize: Dp, iconSize: Dp, onClick: () -> Unit) {
    HapticIconButton(onClick = onClick, modifier = Modifier.size(buttonSize).testTag("nowPlayingQueueButton")) {
        VinylKeyIcon(rememberVectorPainter(PlaybackToolbarItem.QUEUE.icon), stringResource(CoreCommonR.string.playlist_queue), iconSize)
    }
}

@Composable
private fun VinylKeyIcon(painter: Painter, description: String, size: Dp) {
    Icon(painter, description, Modifier.size(size))
}
