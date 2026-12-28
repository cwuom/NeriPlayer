package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeckStyle
import moe.ouom.neriplayer.ui.playback.gesture.CoverSteps
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource

/** 两张唱片隔开一点，停着时旁边那张在屏幕外面；到位前的一小段才淡出，平板上也不会露出半张。唱片有分量，滑得比封面慢一些 */
private val VinylMotion = CoverMotion(
    ModCoverMotion(always = true, stiffness = 210f, poses = listOf(ModCoverPose(0.9f, x = 1.05f), ModCoverPose(1f, x = 1.17f, alpha = 0f)))
)

/** 播放页打开的第一帧就要画对样子，封面才知道该飞去哪里，所以由常驻的地方提前读好 */
internal var shownStyle by mutableStateOf(NowPlayingStyle.COVER)
    private set

/** 一直跟着设置走，应用的最外层和播放页都放一个 */
@Composable
internal fun FollowNowPlayingStyle(settings: SettingsRepository) {
    LaunchedEffect(settings) { settings.nowPlayingStyleFlow.collect { shownStyle = it } }
}

/** 用着「经典唱片」样式时有值，画封面、转场和按键的地方都从这里问 */
internal val LocalVinylPlayer = compositionLocalOf<VinylPlayer?> { null }

/**
 * 「经典唱片」样式。[deckStyle] 要知道画面上正在放的是哪一首；[onTap] 是点一下唱片要做的事，为 null 时照原来的样子打开封面大图
 */
@Stable
internal class VinylPlayer(val deckStyle: (() -> SongItem?) -> CoverDeckStyle, val onTap: (() -> Unit)?, val spin: VinylSpin, val arm: VinylArm)

/** 设置里选的是别的样式时返回 null。[canSwitch] 为 false 时不能滑动换歌 */
@Composable
internal fun rememberVinylPlayer(
    settings: SettingsRepository,
    source: NowPlayingPlaybackSource,
    canSwitch: Boolean,
    onTap: (() -> Unit)?
): VinylPlayer? {
    FollowNowPlayingStyle(settings)
    return rememberVinylPlayer(shownStyle, source, canSwitch, onTap)
}

@Composable
internal fun rememberVinylPlayer(
    style: NowPlayingStyle,
    source: NowPlayingPlaybackSource,
    canSwitch: Boolean,
    onTap: (() -> Unit)?
): VinylPlayer? {
    val spin = remember { VinylSpin() }
    val arm = remember { VinylArm() }
    val tap by rememberUpdatedState(onTap)
    val tappable = onTap != null
    return remember(style, source, canSwitch, tappable) {
        VinylPlayer(vinylDeckStyle(source, canSwitch), { tap?.invoke(); Unit }.takeIf { tappable }, spin, arm)
            .takeIf { style == NowPlayingStyle.VINYL }
    }
}

/** 在房间里说清楚要哪一首，见 [PlayerScriptPort.pickInRoom]；平时就是上一首和下一首 */
internal fun vinylDeckStyle(
    source: NowPlayingPlaybackSource,
    canSwitch: Boolean,
    canStep: (Boolean) -> Boolean = PlayerScriptPort::hasSongTowards,
    pickInRoom: (SongItem, Int) -> Boolean = PlayerScriptPort::pickInRoom
): (() -> SongItem?) -> CoverDeckStyle = { shown ->
    val steps = CoverSteps(canStep) { forward, distance ->
        val picked = shown()?.let { pickInRoom(it, distance) } == true
        if (!picked) if (forward) source.next() else source.previous()
    }
    CoverDeckStyle(VinylMotion, steps.takeIf { canSwitch })
}
