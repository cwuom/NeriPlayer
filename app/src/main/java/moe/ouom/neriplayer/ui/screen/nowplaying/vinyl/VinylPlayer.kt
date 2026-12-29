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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.ui.CoverMotion

/**
 * 唱片离开中间时向外侧过去，退远一些；停着时旁边那张在屏幕外面，到位前的一小段才淡出，平板上也不会露出半张
 *
 * 唱片有分量，滑得比封面慢一些
 */
internal val VinylMotion = CoverMotion(
    ModCoverMotion(
        always = true, stiffness = 210f,
        poses = listOf(
            ModCoverPose(0.5f, x = 0.55f, scale = 0.88f, rotateY = 26f), ModCoverPose(0.88f, x = 0.99f, scale = 0.78f, rotateY = 40f),
            ModCoverPose(1f, x = 1.14f, scale = 0.76f, rotateY = 43f, alpha = 0f)
        )
    )
)

/** 播放页打开的第一帧就要画对样子，封面才知道该飞去哪里，所以由常驻的地方提前读好 */
internal var shownStyle by mutableStateOf(NowPlayingStyle.COVER)
    private set

/** 一直跟着设置走，应用的最外层和播放页都放一个 */
@Composable
internal fun FollowNowPlayingStyle(settings: SettingsRepository) {
    LaunchedEffect(settings) { settings.nowPlayingStyleFlow.collect { shownStyle = it } }
}

/** 界面还没画之前先读一次。读不出来就照封面样式打开，不耽误启动 */
internal suspend fun readNowPlayingStyle(settings: SettingsRepository) {
    settings.nowPlayingStyleFlow.catch { NPLogger.w("VinylPlayer", "could not read the player style before the first frame", it) }
        .firstOrNull()?.let { shownStyle = it }
}

/** 用着「经典唱片」样式时有值，画封面、转场和按键的地方都从这里问 */
internal val LocalVinylPlayer = compositionLocalOf<VinylPlayer?> { null }

/** 「经典唱片」样式。[onTap] 是点一下唱片要做的事，为 null 时照原来的样子打开封面大图 */
@Stable
internal class VinylPlayer(val onTap: (() -> Unit)?, val spin: VinylSpin, val arm: VinylArm)

/** 设置里选的是别的样式时返回 null */
@Composable
internal fun rememberVinylPlayer(settings: SettingsRepository, onTap: (() -> Unit)?): VinylPlayer? {
    FollowNowPlayingStyle(settings)
    return rememberVinylPlayer(shownStyle, onTap)
}

@Composable
internal fun rememberVinylPlayer(style: NowPlayingStyle, onTap: (() -> Unit)?): VinylPlayer? {
    val spin = remember { VinylSpin() }
    val arm = remember { VinylArm() }
    val tap by rememberUpdatedState(onTap)
    val tappable = onTap != null
    return remember(style, tappable) {
        VinylPlayer({ tap?.invoke(); Unit }.takeIf { tappable }, spin, arm).takeIf { style == NowPlayingStyle.VINYL }
    }
}
