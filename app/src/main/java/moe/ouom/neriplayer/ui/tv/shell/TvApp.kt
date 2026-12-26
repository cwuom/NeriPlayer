package moe.ouom.neriplayer.ui.tv.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.NowPlayingPresentationEffects
import moe.ouom.neriplayer.ui.bigscreen.component.BigAmbience
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigFocusLayer
import moe.ouom.neriplayer.ui.bigscreen.component.BigLeavingContent
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigAmbience
import moe.ouom.neriplayer.ui.bigscreen.component.inertWhile
import moe.ouom.neriplayer.ui.bigscreen.component.opensItemMenu
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModPages
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigMessages
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPage
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageContent
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageEntry
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageHost
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.bigscreen.shell.bigSectionOf
import moe.ouom.neriplayer.ui.bigscreen.shell.rememberBigNavigator
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.tv.component.TvBackdrop
import moe.ouom.neriplayer.ui.tv.component.tvAmbienceSupported
import moe.ouom.neriplayer.ui.tv.home.TvHomeHero
import moe.ouom.neriplayer.ui.tv.player.TvPlayerPage
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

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
    state: BigAppState,
    shortcuts: @Composable (navigate: (String) -> Unit) -> Unit,
    dialogs: @Composable () -> Unit
) = TvCanvas {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val navigator = rememberBigNavigator()
    val panels = remember { BigPanelState() }
    val ambience = remember(context) { if (tvAmbienceSupported(context)) BigAmbience() else null }
    val environment = remember(context, state.playback) {
        BigEnvironment(context, scope, navigator, panels, state.playback) { state.nowPlaying.show = true }
    }
    SideEffect { environment.offlineMode = state.offlineMode }
    shortcuts { route ->
        panels.close()
        navigator.select(bigSectionOf(route))
    }
    BigModPages(environment) { state.nowPlaying.show = false }
    NowPlayingPresentationEffects(
        nowPlayingShown = { state.nowPlaying.show },
        lifecycleResumed = state.lifecycleResumed,
        audioReactiveEnabled = false,
        keepScreenOn = state.keepScreenOn
    )
    CompositionLocalProvider(
        LocalBigScreen provides environment,
        LocalBigAmbience provides ambience,
        LocalPageSongPlayer provides remember(state.playback) { state.playback.pageSongs() }
    ) {
        val player = updateTransition(state.nowPlaying.show, label = "tv_player")
        BigFocusLayer(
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
            BigLeavingContent(!open) {
                Box(Modifier.fillMaxSize().inertWhile(!open)) {
                    TvPlayerPage(state.visual.song, state.visual.displayCoverUrl, open) { state.nowPlaying.show = false }
                }
            }
        }
        BigMessages()
        dialogs()
    }
}

@Composable
private fun TvShell(state: BigAppState, environment: BigEnvironment, ambience: BigAmbience?) {
    if (ambience != null) TvBackdrop(ambience, state.visual.displayCoverUrl, state.offlineMode)
    BigPanelHost(environment.panels, Modifier.fillMaxSize()) {
        TvPages(
            navigator = environment.navigator,
            song = state.visual.song,
            coverUrl = state.visual.displayCoverUrl,
            covered = { environment.panels.content != null || state.nowPlaying.show },
            onOpenPlayer = environment.openPlayer,
            modifier = Modifier.fillMaxSize().onKeyEvent { it.opensPlayer(state, environment) }
        ) { page -> BigPageContent(page, state) { TvHomeHero(state.visual.song, state.visual.displayCoverUrl) } }
    }
}

/** 上面一排导航，下面是当前这一页。焦点在两边之间怎么走都在这里决定 */
@Composable
internal fun TvPages(
    navigator: BigNavigator,
    song: SongItem?,
    coverUrl: String?,
    covered: () -> Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier,
    content: @Composable (BigPage) -> Unit
) {
    val bar = remember { FocusRequester() }
    var barFocused by remember { mutableStateOf(false) }
    // 每次按确定选栏目都把焦点送进内容，重复选当前这一栏也一样
    var entries by remember { mutableIntStateOf(0) }
    val entry = remember { BigPageEntry() }
    // 手指或空中鼠标点过以后哪里都没有焦点，返回键不用先回导航栏
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    TvShellBackHandlers(navigator, entry, barFocused || touch, toBar = { runCatching { bar.requestFocus() }.getOrDefault(false) })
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
        BigPageHost(navigator, bar, entry, entries, covered, Modifier.weight(1f), content = content)
    }
}

/** 菜单键没被卡片用掉时直接打开播放页，省得从列表深处走回顶上 */
private fun KeyEvent.opensPlayer(state: BigAppState, environment: BigEnvironment): Boolean =
    state.visual.song != null && opensItemMenu(environment.openPlayer)

/** 返回键：先退回上一级，再回到导航栏，再回首页，最后才离开应用 */
@Composable
internal fun TvShellBackHandlers(navigator: BigNavigator, entry: BigPageEntry, barFocused: Boolean, toBar: () -> Boolean) {
    BigBackHandler(enabled = !navigator.canGoBack && barFocused && navigator.section != navigator.start) {
        entry.stayInBar()
        navigator.select(navigator.start)
    }
    BigBackHandler(enabled = !navigator.canGoBack && !barFocused) {
        entry.stayInBar()
        toBar()
    }
    BigBackHandler(enabled = navigator.canGoBack) {
        entry.intoPage()
        navigator.back()
    }
}
