package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.compose.runtime.Stable
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.AppPlaybackVisual
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomeModules
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot

/** 和手机界面共用的状态，都来自应用根部 */
@Stable
internal class BigAppState(
    val usage: HomeUsageSnapshot,
    val modules: BigHomeModules,
    val nowPlaying: AppNowPlayingState,
    val playback: AppPlaybackActions,
    val visual: AppPlaybackVisual,
    val offlineMode: Boolean,
    val lifecycleResumed: Boolean,
    val keepScreenOn: Boolean,
    val podcastEnabled: Boolean = true
)
