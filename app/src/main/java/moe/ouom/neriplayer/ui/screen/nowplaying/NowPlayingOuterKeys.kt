package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylPlayModeButton
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylQueueButton
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.outset

/** 随机和循环现在各是什么状态 */
internal data class NowPlayingModes(
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val heartbeatEnabled: Boolean,
    val heartbeatAvailable: Boolean
)

/** 播放键那一排最外面的两个按键有多大，亮起来时是什么颜色 */
internal class NowPlayingOuterKeyStyle(val buttonSize: Dp, val iconSize: Dp, val activeColor: Color, val vinyl: Boolean) {
    /** 按键比图标多出来的一圈。往外挪这么多，图标的边才和进度条对齐 */
    val outset: Dp get() = (buttonSize - iconSize) / 2
}

/** 播放键那一排怎么占宽度。「经典唱片」样式里铺满整行，和进度条一样宽 */
internal fun Modifier.nowPlayingKeyRow(tabletop: Boolean, style: NowPlayingOuterKeyStyle): Modifier = when {
    tabletop -> fillMaxWidth()
    style.vinyl -> fillMaxWidth().outset(style.outset)
    else -> this
}

internal fun nowPlayingKeyArrangement(tabletop: Boolean, style: NowPlayingOuterKeyStyle, spacing: Dp): Arrangement.Horizontal = when {
    tabletop -> NowPlayingTabletopGrid
    style.vinyl -> Arrangement.SpaceBetween
    else -> Arrangement.spacedBy(spacing)
}

/** 最左边的按键：平时是随机，「经典唱片」样式里随机和循环合成一个 */
@Composable
internal fun NowPlayingFirstKey(playbackSource: NowPlayingPlaybackSource, modes: NowPlayingModes, style: NowPlayingOuterKeyStyle) {
    if (style.vinyl) return VinylPlayModeButton(playbackSource, modes, style.buttonSize, style.iconSize)
    NowPlayingShuffleModeButton(
        playbackSource = playbackSource,
        shuffleEnabled = modes.shuffleEnabled,
        heartbeatEnabled = modes.heartbeatEnabled,
        heartbeatAvailable = modes.heartbeatAvailable,
        buttonSize = style.buttonSize,
        iconSize = style.iconSize,
        activeColor = style.activeColor,
        inactiveColor = LocalContentColor.current
    )
}

/** 最右边的按键：平时是循环，「经典唱片」样式里是播放列表 */
@Composable
internal fun NowPlayingLastKey(
    playbackSource: NowPlayingPlaybackSource,
    repeatMode: Int,
    style: NowPlayingOuterKeyStyle,
    onQueue: () -> Unit
) {
    if (style.vinyl) return VinylQueueButton(style.buttonSize, style.iconSize, onQueue)
    HapticIconButton(onClick = { playbackSource.cycleRepeatMode() }, modifier = Modifier.size(style.buttonSize)) {
        Icon(
            imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Outlined.Repeat,
            contentDescription = stringResource(CoreCommonR.string.player_repeat),
            modifier = Modifier.size(style.iconSize),
            tint = if (repeatMode != Player.REPEAT_MODE_OFF) style.activeColor else LocalContentColor.current
        )
    }
}
