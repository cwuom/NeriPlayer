package moe.ouom.neriplayer.ui.tv.shell

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.AppPlaybackVisual
import moe.ouom.neriplayer.ui.NowPlayingPresentationEffects
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.tv.collection.TvCollectionPage
import moe.ouom.neriplayer.ui.tv.component.LocalTvAmbience
import moe.ouom.neriplayer.ui.tv.component.LocalTvSpace
import moe.ouom.neriplayer.ui.tv.component.TvAmbience
import moe.ouom.neriplayer.ui.tv.component.TvBackdrop
import moe.ouom.neriplayer.ui.tv.component.TvFocusLayer
import moe.ouom.neriplayer.ui.tv.component.TvKeySoundHost
import moe.ouom.neriplayer.ui.tv.component.TvKeyboardHost
import moe.ouom.neriplayer.ui.tv.component.TvLeavingContent
import moe.ouom.neriplayer.ui.tv.component.TvPanelHost
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.component.TvPivotSpec
import moe.ouom.neriplayer.ui.tv.component.TvScreenSpace
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.inertWhile
import moe.ouom.neriplayer.ui.tv.component.opensTvMenu
import moe.ouom.neriplayer.ui.tv.component.tvAmbienceSupported
import moe.ouom.neriplayer.ui.tv.component.tvDensity
import moe.ouom.neriplayer.ui.tv.home.TvHomeModules
import moe.ouom.neriplayer.ui.tv.home.TvHomePage
import moe.ouom.neriplayer.ui.tv.library.TvLibraryPage
import moe.ouom.neriplayer.ui.tv.player.TvPlayerPage
import moe.ouom.neriplayer.ui.tv.search.TvSearchPage
import moe.ouom.neriplayer.ui.tv.settings.TvSettingsPage
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 电视界面和手机界面共用的状态，都来自应用根部 */
@Stable
internal class TvAppState(
    val usage: HomeUsageSnapshot,
    val modules: TvHomeModules,
    val nowPlaying: AppNowPlayingState,
    val playback: AppPlaybackActions,
    val visual: AppPlaybackVisual,
    val offlineMode: Boolean,
    val lifecycleResumed: Boolean,
    val keepScreenOn: Boolean
)

private const val PlayerFadeMillis = 280
private const val PlayerLeaveMillis = 200
private const val PlayerRise = 14

/**
 * 电视界面的根
 *
 * 上面导航、下面内容、播放页盖在最上面。整套界面只靠方向键、确定键和返回键就能走完
 */
@Composable
internal fun TvApp(
    state: TvAppState,
    shortcuts: @Composable (navigate: (String) -> Unit) -> Unit,
    dialogs: @Composable () -> Unit
) = TvCanvas {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val navigator = rememberTvNavigator()
    val panels = remember { TvPanelState() }
    val ambience = remember(context) { if (tvAmbienceSupported(context)) TvAmbience() else null }
    val environment = remember(context, state.playback) {
        TvEnvironment(context, scope, navigator, panels, state.playback) { state.nowPlaying.show = true }
    }
    SideEffect { environment.offlineMode = state.offlineMode }
    shortcuts { route ->
        panels.close()
        navigator.select(tvSectionOf(route))
    }
    NowPlayingPresentationEffects(
        nowPlayingShown = { state.nowPlaying.show },
        lifecycleResumed = state.lifecycleResumed,
        audioReactiveEnabled = false,
        keepScreenOn = state.keepScreenOn
    )
    CompositionLocalProvider(
        LocalTv provides environment,
        LocalTvAmbience provides ambience,
        LocalPageSongPlayer provides remember(state.playback) { state.playback.pageSongs() }
    ) {
        val player = updateTransition(state.nowPlaying.show, label = "tv_player")
        TvFocusLayer(
            covered = state.nowPlaying.show,
            // 播放页完全盖住以后，下面不用再画
            modifier = Modifier.fillMaxSize().drawWithContent { if (!player.currentState || !player.targetState) drawContent() }
        ) {
            TvShell(state, environment, ambience)
        }
        player.AnimatedVisibility(
            visible = { it },
            enter = fadeIn(tween(PlayerFadeMillis)) + slideInVertically(NeriMotion.smooth()) { it / PlayerRise },
            exit = fadeOut(tween(PlayerLeaveMillis)) + slideOutVertically(tween(PlayerLeaveMillis)) { it / PlayerRise }
        ) {
            val open = state.nowPlaying.show
            TvLeavingContent(!open) {
                Box(Modifier.fillMaxSize().inertWhile(!open)) {
                    TvPlayerPage(state.visual.song, state.visual.displayCoverUrl, open) { state.nowPlaying.show = false }
                }
            }
        }
        TvMessages()
        dialogs()
    }
}

/** 统一大小、统一深色，并让列表按电视的习惯滚动 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvCanvas(content: @Composable BoxScope.() -> Unit) {
    val window = LocalWindowInfo.current.containerSize
    val base = LocalDensity.current
    TvHideSystemBars()
    CompositionLocalProvider(
        LocalTvSpace provides TvScreenSpace,
        LocalDensity provides remember(window, base) { tvDensity(window.width, window.height, base) },
        LocalBringIntoViewSpec provides TvPivotSpec,
        LocalContentColor provides MaterialTheme.colorScheme.onSurface
    ) {
        val scheme = MaterialTheme.colorScheme
        val glow = Brush.radialGradient(listOf(scheme.primary.copy(alpha = 0.13f), Color.Transparent), center = Offset.Zero, radius = maxOf(window.height * 1.2f, 1f))
        TvKeyboardHost {
            TvKeySoundHost { Box(Modifier.fillMaxSize().background(scheme.background).background(glow), content = content) }
        }
    }
}

/** 不少盒子跑的是手机或平板的系统，会带着状态栏和导航栏 */
@Composable
private fun TvHideSystemBars() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

internal fun tvSectionOf(route: String): TvSection = when (route) {
    Destinations.Explore.route -> TvSection.Search
    Destinations.Library.route -> TvSection.Library
    Destinations.Settings.route -> TvSection.Settings
    else -> TvSection.Home
}

@Composable
private fun TvShell(state: TvAppState, environment: TvEnvironment, ambience: TvAmbience?) {
    if (ambience != null) TvBackdrop(ambience, state.visual.displayCoverUrl, state.offlineMode)
    TvPanelHost(environment.panels, Modifier.fillMaxSize()) {
        TvPages(
            navigator = environment.navigator,
            song = state.visual.song,
            coverUrl = state.visual.displayCoverUrl,
            covered = { environment.panels.content != null || state.nowPlaying.show },
            onOpenPlayer = environment.openPlayer,
            modifier = Modifier.fillMaxSize().onKeyEvent { it.opensPlayer(state, environment) }
        ) { TvPageContent(it, state) }
    }
}

/** 上面一排导航，下面是当前这一页。焦点在两边之间怎么走都在这里决定 */
@Composable
internal fun TvPages(
    navigator: TvNavigator,
    song: SongItem?,
    coverUrl: String?,
    covered: () -> Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier,
    content: @Composable (TvPage) -> Unit
) {
    val bar = remember { FocusRequester() }
    var barFocused by remember { mutableStateOf(false) }
    // 每次按确定选栏目都把焦点送进内容，重复选当前这一栏也一样
    var entries by remember { mutableIntStateOf(0) }
    val entry = remember { TvPageEntry() }
    TvShellBackHandlers(navigator, entry, barFocused, toBar = { runCatching { bar.requestFocus() }.getOrDefault(false) })
    Column(modifier.onPreviewKeyEvent(entry::onKey)) {
        TvTopBar(
            navigator = navigator,
            song = song,
            coverUrl = coverUrl,
            requester = bar,
            onFocusSelect = { section ->
                if (entry.barByUser) {
                    entry.stayInBar()
                    navigator.select(section)
                }
                entry.barByUser
            },
            onEnter = {
                entry.intoPage()
                navigator.select(it)
                entries++
            },
            onOpenPlayer = onOpenPlayer,
            modifier = Modifier.onFocusChanged {
                barFocused = it.hasFocus
                entry.onBarFocus(it.hasFocus)
            }
        )
        TvPageHost(navigator, bar, entry, entries, covered, Modifier.weight(1f), content = content)
    }
}

/** 菜单键没被卡片用掉时直接打开播放页，省得从列表深处走回顶上 */
private fun KeyEvent.opensPlayer(state: TvAppState, environment: TvEnvironment): Boolean =
    state.visual.song != null && opensTvMenu(environment.openPlayer)

@Composable
internal fun TvPageContent(page: TvPage, state: TvAppState) = when (page) {
    is TvPage.Root -> TvRootPage(page.section, state)
    is TvPage.Songs -> TvCollectionPage(page.collection)
}

@Composable
private fun TvRootPage(section: TvSection, state: TvAppState) = when (section) {
    TvSection.Search -> TvSearchPage()
    TvSection.Home -> TvHomePage(state, hero = !LocalTvSpace.current.touch)
    TvSection.Library -> TvLibraryPage()
    TvSection.Settings -> TvSettingsPage()
}

/** 操作结果的提示，停在屏幕下方 */
@Composable
internal fun BoxScope.TvMessages() {
    val host = remember { SnackbarHostState() }
    AppFeedbackHostEffect(host)
    SnackbarHost(host, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp)) { data ->
        Box(
            Modifier
                .background(MaterialTheme.colorScheme.inverseSurface, CircleShape)
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            Text(data.visuals.message, style = TvText.title, color = MaterialTheme.colorScheme.inverseOnSurface, maxLines = 2)
        }
    }
}
