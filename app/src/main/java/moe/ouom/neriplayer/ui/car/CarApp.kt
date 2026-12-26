package moe.ouom.neriplayer.ui.car

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.NowPlayingPresentationEffects
import moe.ouom.neriplayer.ui.component.common.rememberPredictiveDismissState
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.tv.component.LocalTvSpace
import moe.ouom.neriplayer.ui.tv.component.TvBackHandler
import moe.ouom.neriplayer.ui.tv.component.TvKeySoundHost
import moe.ouom.neriplayer.ui.tv.component.TvKeyboardHost
import moe.ouom.neriplayer.ui.tv.component.TvPanelHost
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.component.TvSteadyFrame
import moe.ouom.neriplayer.ui.tv.component.tvAppear
import moe.ouom.neriplayer.ui.tv.player.TvPlayerLyrics
import moe.ouom.neriplayer.ui.tv.player.TvQueuePanel
import moe.ouom.neriplayer.ui.tv.player.rememberTvLyrics
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvAppState
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.tv.shell.TvMessages
import moe.ouom.neriplayer.ui.tv.shell.TvPageContent
import moe.ouom.neriplayer.ui.tv.shell.TvPageEntry
import moe.ouom.neriplayer.ui.tv.shell.TvPageHost
import moe.ouom.neriplayer.ui.tv.shell.TvSection
import moe.ouom.neriplayer.ui.tv.shell.rememberTvNavigator
import moe.ouom.neriplayer.ui.tv.shell.rememberTvPageStates
import moe.ouom.neriplayer.ui.tv.shell.tvSectionOf
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 内容区现在放什么；播放器一直在旁边，不会被盖住 */
internal enum class CarView { Pages, Lyrics, Queue }

/**
 * 车机界面的根
 *
 * 播放器一直停在固定的位置，不管在翻什么，暂停和切歌都只要点一下。
 * 点歌之后停在原来的列表上，不跳到别的页面
 */
@Composable
internal fun CarApp(
    state: TvAppState,
    shortcuts: @Composable (navigate: (String) -> Unit) -> Unit,
    dialogs: @Composable () -> Unit
) = CarCanvas { wide ->
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val navigator = rememberTvNavigator()
    val panels = remember { TvPanelState() }
    var view by rememberSaveable { mutableStateOf(CarView.Pages) }
    val playback = rememberQuietPlayback(state.playback)
    val environment = remember(context, playback) { TvEnvironment(context, scope, navigator, panels, playback) { view = CarView.Lyrics } }
    SideEffect { environment.offlineMode = state.offlineMode }
    shortcuts { route ->
        panels.close()
        view = CarView.Pages
        navigator.select(tvSectionOf(route))
    }
    // 从通知或桌面快捷方式要求打开播放页时换成歌词
    LaunchedEffect(state.nowPlaying.show) {
        if (!state.nowPlaying.show) return@LaunchedEffect
        panels.close()
        view = CarView.Lyrics
        state.nowPlaying.show = false
    }
    NowPlayingPresentationEffects(
        nowPlayingShown = { view == CarView.Lyrics },
        lifecycleResumed = state.lifecycleResumed,
        audioReactiveEnabled = false,
        keepScreenOn = state.keepScreenOn
    )
    CompositionLocalProvider(
        LocalTv provides environment,
        LocalPageSongPlayer provides remember(playback) { playback.pageSongs() }
    ) {
        TvPanelHost(panels, Modifier.fillMaxSize()) {
            CarShell(state, environment, view, onView = { view = it }, wide = wide)
        }
        TvMessages()
        dialogs()
    }
}

/** 点歌时播放动作会要求打开播放页，车机上的播放器一直都在，把这个要求丢掉 */
@Composable
private fun rememberQuietPlayback(playback: AppPlaybackActions): AppPlaybackActions {
    val dismiss = rememberPredictiveDismissState()
    return remember(playback, dismiss) {
        val ignored = AppNowPlayingState(
            show = mutableStateOf(false),
            overlayMounted = mutableStateOf(false),
            dismissState = dismiss,
            backRevealing = mutableStateOf(false),
            showLyrics = mutableStateOf(false),
            sourceRoute = mutableStateOf(null),
            restoreLyricsAfterAlbumBack = mutableStateOf(false),
            lyricsAlbumRouteObserved = mutableStateOf(false)
        )
        AppPlaybackActions(ignored, playback.scheduleAudioServiceStart)
    }
}

/** 让开系统栏和屏幕缺口，再按剩下的大小决定按钮和字多大 */
@Composable
internal fun CarCanvas(content: @Composable BoxScope.(wide: Boolean) -> Unit) = TvKeyboardHost {
    val base = LocalDensity.current
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TvSteadyFrame(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) { size ->
            CompositionLocalProvider(
                LocalDensity provides remember(size, base) { carDensity(size.width, size.height, base) },
                LocalTvSpace provides CarSpace,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground
            ) {
                TvKeySoundHost { Box(Modifier.fillMaxSize()) { content(isWideCarScreen(size.width, size.height)) } }
            }
        }
    }
}

@Stable
private class CarNavigation(val state: TvAppState, val environment: TvEnvironment, val view: CarView, val onView: (CarView) -> Unit) {
    val canGoBack: Boolean get() = view != CarView.Pages || environment.navigator.canGoBack

    fun back() {
        if (view != CarView.Pages) onView(CarView.Pages) else environment.navigator.back()
    }

    fun toggle(target: CarView) = onView(if (view == target) CarView.Pages else target)
}

@Composable
private fun CarShell(state: TvAppState, environment: TvEnvironment, view: CarView, onView: (CarView) -> Unit, wide: Boolean) {
    val navigation = CarNavigation(state, environment, view, onView)
    val content = remember { FocusRequester() }
    val entry = remember { TvPageEntry() }
    val player = Modifier.onFocusChanged { entry.outside = it.hasFocus }
    if (wide) {
        Row(Modifier.contentFirst(content).fillMaxSize().padding(start = 12.dp, top = 8.dp, bottom = 10.dp)) {
            CarPlayerPane(navigation.playerActions(), player.fillMaxHeight().width(carPlayerWidth()))
            CarContent(navigation, entry, Modifier.weight(1f).fillMaxHeight().focusRequester(content).focusGroup())
        }
    } else {
        Column(Modifier.contentFirst(content).fillMaxSize().padding(top = 8.dp)) {
            CarContent(navigation, entry, Modifier.weight(1f).fillMaxWidth().focusRequester(content).focusGroup())
            CarPlayerBar(navigation.playerActions(), player.fillMaxWidth().height(CarPlayerBarHeight).padding(start = 12.dp, end = 12.dp, bottom = 10.dp))
        }
    }
}

/** 点过屏幕再转旋钮，或者拿着焦点的按钮消失时，焦点从头开始：先到正在看的内容，而不是旁边的播放器 */
internal fun Modifier.contentFirst(content: FocusRequester): Modifier = focusProperties {
    onEnter = { if (requestedFocusDirection != FocusDirection.Enter) content.requestFocus() }
}.focusGroup()

private fun CarNavigation.playerActions() = CarPlayerActions(
    song = state.visual.song,
    coverUrl = state.visual.displayCoverUrl,
    view = view,
    onToggle = ::toggle
)

@Composable
private fun carPlayerWidth(): Dp {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { (window.width * 0.36f).toDp() }.coerceIn(236.dp, 340.dp)
}

private val ViewShift = 36.dp

@Composable
private fun CarLyrics(song: SongItem?, modifier: Modifier) =
    TvPlayerLyrics(rememberTvLyrics(song), LyricSizeSp, modifier.padding(horizontal = 24.dp))

private const val LyricSizeSp = 30f

@Composable
private fun CarContent(navigation: CarNavigation, entry: TvPageEntry, modifier: Modifier) {
    val environment = navigation.environment
    val navigator = environment.navigator
    val bar = remember { FocusRequester() }
    // 看歌词和队列时整页会被换掉，状态放在外面，回来时搜索词和位置都还在
    val pages = rememberTvPageStates()
    TvBackHandler(enabled = !navigation.canGoBack && navigator.section != TvSection.Home) { navigator.select(TvSection.Home) }
    TvBackHandler(enabled = navigation.canGoBack, onBack = navigation::back)
    Column(modifier.onPreviewKeyEvent(entry::onKey)) {
        CarTabs(
            section = navigator.section.takeIf { navigation.view == CarView.Pages },
            canGoBack = navigation.canGoBack,
            requester = bar,
            onBack = navigation::back,
            onSelect = {
                navigation.onView(CarView.Pages)
                navigator.select(it)
            },
            movedByUser = entry::barByUser,
            modifier = Modifier.onFocusChanged { entry.onBarFocus(it.hasFocus) }
        )
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
            when (navigation.view) {
                CarView.Pages -> TvPageHost(navigator, bar, entry, 0, { environment.panels.content != null }, Modifier.fillMaxSize(), pages) {
                    TvPageContent(it, navigation.state)
                }
                // 歌词和队列从播放器那边出来
                CarView.Lyrics -> CarLyrics(navigation.state.visual.song, Modifier.fillMaxSize().tvAppear(fromX = -ViewShift))
                CarView.Queue -> Column(Modifier.fillMaxSize().tvAppear(fromX = -ViewShift).padding(horizontal = 12.dp), verticalArrangement = Arrangement.Top) {
                    TvQueuePanel(onPlay = PlayerManager::playFromQueue)
                }
            }
        }
    }
}
