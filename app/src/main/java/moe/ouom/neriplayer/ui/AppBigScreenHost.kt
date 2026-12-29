package moe.ouom.neriplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.bigscreen.home.bigHomeModules
import moe.ouom.neriplayer.ui.bigscreen.settings.LocalBigLanguageChange
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.car.CarApp
import moe.ouom.neriplayer.ui.car.CarCanvas
import moe.ouom.neriplayer.ui.car.drive.CarDriveMode
import moe.ouom.neriplayer.ui.car.drive.rememberCarDriveMode
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLineSpacingScale
import moe.ouom.neriplayer.ui.tv.shell.TvApp
import moe.ouom.neriplayer.ui.tv.shell.TvCanvas

/** 大屏界面里整个应用都要知道的状态。应用根部只问能不能弹提醒，不用认识车机 */
@Stable
internal class AppBigScreenState(val drive: CarDriveMode?) {
    val holdsPrompts: () -> Boolean = { drive?.active == true }
}

@Composable
internal fun rememberAppBigScreenState(car: Boolean, watched: Boolean): AppBigScreenState {
    val drive = if (car) rememberCarDriveMode(watched) else null
    return remember(drive) { AppBigScreenState(drive) }
}

/** 把应用根部的状态接到电视或车机界面上，对应手机的 NeriAppNavigationHost。只有这个文件同时认识两边 */
@Composable
internal fun AppBigScreenHost(
    screen: AppBigScreenState,
    prefs: NeriAppPreferences,
    home: AppHomeAvailability,
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    visuals: AppPlaybackVisuals,
    globalDialogs: AppGlobalDialogs,
    repo: SettingsRepository,
    scope: CoroutineScope,
    lifecycleResumed: Boolean,
    offlineMode: Boolean,
    launcherShortcutRequest: LauncherShortcutRequest?,
    playbackBootstrapReady: Boolean,
    onLauncherShortcutRequestConsumed: (LauncherShortcutRequest) -> Unit,
    onLanguageChanged: (LanguageManager.Language) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val podcastEnabled by repo.neteasePodcastEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val state = BigAppState(
        usage = home.usageSnapshot,
        modules = prefs.bigHomeModules(podcastEnabled),
        nowPlaying = nowPlaying,
        playback = playback,
        visual = visuals.visual,
        offlineMode = offlineMode,
        lifecycleResumed = lifecycleResumed,
        keepScreenOn = prefs.nowPlayingKeepScreenOn,
        podcastEnabled = podcastEnabled
    )
    CompositionLocalProvider(
        LocalLyricLineSpacingScale provides prefs.lyricLineSpacingScale,
        LocalBigLanguageChange provides { language ->
            LanguageManager.setLanguage(context, language)
            onLanguageChanged(language)
        }
    ) {
        val shortcuts: @Composable ((String) -> Unit) -> Unit = { navigate ->
            AppLauncherShortcutEffect(
                launcherShortcutRequest = launcherShortcutRequest,
                playbackBootstrapReady = playbackBootstrapReady,
                nowPlaying = nowPlaying,
                playback = playback,
                context = context,
                composeResources = resources,
                navigateToMainTab = navigate,
                onRequestConsumed = onLauncherShortcutRequestConsumed
            )
        }
        val dialogs = @Composable { NeriAppGlobalDialogs(globalDialogs, context, scope, repo) }
        if (screen.drive != null) CarApp(state, shortcuts, dialogs, screen.drive) else TvApp(state, shortcuts, dialogs)
    }
}

/** 还没进主界面时（欢迎页）用的画布，和主界面同样的大小规则 */
@Composable
internal fun AppBigScreenCanvas(car: Boolean, content: @Composable () -> Unit) {
    if (car) CarCanvas { content() } else TvCanvas { content() }
}
