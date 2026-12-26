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
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigKeySoundHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigKeyboardHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigSteadyFrame
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace
import moe.ouom.neriplayer.ui.bigscreen.component.bigAppear
import moe.ouom.neriplayer.ui.bigscreen.component.rememberMoved
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModPages
import moe.ouom.neriplayer.ui.bigscreen.player.BigPlayerLyrics
import moe.ouom.neriplayer.ui.bigscreen.player.BigQueuePanel
import moe.ouom.neriplayer.ui.bigscreen.player.rememberBigLyrics
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigMessages
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageContent
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageEntry
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageHost
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageStates
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.bigscreen.shell.bigSectionOf
import moe.ouom.neriplayer.ui.bigscreen.shell.rememberBigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.rememberBigPageStates
import moe.ouom.neriplayer.ui.car.drive.CarDriveClosesPanels
import moe.ouom.neriplayer.ui.car.drive.CarDriveShell
import moe.ouom.neriplayer.ui.car.drive.rememberCarDriveMode
import moe.ouom.neriplayer.ui.component.common.rememberPredictiveDismissState
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 内容区现在放什么；播放器一直在旁边，不会被盖住 */
internal enum class CarView { Pages, Lyrics, Queue }

/**
 * 车机界面的根
 *
 * 播放器一直停在固定的位置，不管在翻什么，暂停和切歌都只要点一下。
 * 点歌之后停在原来的列表上，不跳到别的页面。
 * 驾驶模式只留最常用的几个大按钮，退出后原来的页面还在
 */
@Composable
internal fun CarApp(
    state: BigAppState,
    shortcuts: @Composable (navigate: (String) -> Unit) -> Unit,
    dialogs: @Composable () -> Unit
) = CarCanvas { wide ->
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val navigator = rememberBigNavigator()
    val panels = remember { BigPanelState() }
    val drive = rememberCarDriveMode(watched = state.lifecycleResumed)
    // 看歌词、看队列和驾驶时整页会被换掉，状态放在外面，回来时搜索词和位置都还在
    val pages = rememberBigPageStates()
    var view by rememberSaveable { mutableStateOf(CarView.Pages) }
    val playback = rememberQuietPlayback(state.playback)
    val environment = remember(context, playback) { BigEnvironment(context, scope, navigator, panels, playback) { view = CarView.Lyrics } }
    SideEffect { environment.offlineMode = state.offlineMode }
    shortcuts { route ->
        panels.close()
        view = CarView.Pages
        navigator.select(bigSectionOf(route))
    }
    // 从通知或桌面快捷方式要求打开播放页时换成歌词
    LaunchedEffect(state.nowPlaying.show) {
        if (!state.nowPlaying.show) return@LaunchedEffect
        panels.close()
        if (!drive.active) view = CarView.Lyrics
        state.nowPlaying.show = false
    }
    CarDriveClosesPanels(drive.active, panels)
    LaunchedEffect(drive.active) { if (drive.active) view = CarView.Pages }
    BigModPages(environment) { view = CarView.Pages }
    NowPlayingPresentationEffects(
        nowPlayingShown = { drive.active || view == CarView.Lyrics },
        lifecycleResumed = state.lifecycleResumed,
        audioReactiveEnabled = false,
        keepScreenOn = state.keepScreenOn
    )
    CompositionLocalProvider(
        LocalBigScreen provides environment,
        LocalPageSongPlayer provides remember(playback) { playback.pageSongs() }
    ) {
        BigPanelHost(panels, Modifier.fillMaxSize()) {
            if (drive.active) CarDriveShell(state, drive, wide)
            else CarShell(CarNavigation(state, environment, view, onView = { view = it }, drive::enter), pages, wide)
        }
        BigMessages()
        // 流量提醒这类对话框等退出驾驶模式再问
        if (!drive.active) dialogs()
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
internal fun CarCanvas(content: @Composable BoxScope.(wide: Boolean) -> Unit) = BigKeyboardHost {
    val base = LocalDensity.current
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        BigSteadyFrame(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) { size ->
            CompositionLocalProvider(
                LocalDensity provides remember(size, base) { carDensity(size.width, size.height, base) },
                LocalBigSpace provides CarSpace,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground
            ) {
                val layout = remember { CarLayoutMemory() }
                BigKeySoundHost { Box(Modifier.fillMaxSize()) { content(layout.next(size.width, size.height)) } }
            }
        }
    }
}

@Stable
private class CarNavigation(
    val state: BigAppState, val environment: BigEnvironment, val view: CarView, val onView: (CarView) -> Unit, val onDrive: () -> Unit
) {
    val canGoBack: Boolean get() = view != CarView.Pages || environment.navigator.canGoBack

    fun back() {
        if (view != CarView.Pages) onView(CarView.Pages) else environment.navigator.back()
    }

    fun toggle(target: CarView) = onView(if (view == target) CarView.Pages else target)
}

@Composable
private fun CarShell(navigation: CarNavigation, pages: BigPageStates, wide: Boolean) {
    val content = remember { FocusRequester() }
    val entry = remember { BigPageEntry() }
    CarFrame(wide, content, page = { CarContent(navigation, pages, entry, it) }) { modifier ->
        val player = modifier.onFocusChanged { entry.outside = it.hasFocus }
        if (wide) CarPlayerPane(navigation.playerActions(), player.fillMaxHeight().width(carPlayerWidth(CarButtons, share = 0.36f, max = 340.dp)))
        else CarPlayerBar(navigation.playerActions(), player.fillMaxWidth().height(CarPlayerBarHeight).padding(start = 12.dp, end = 12.dp, bottom = 10.dp))
    }
}

/** 屏幕宽时播放器在左边，窄时在下面。转屏换排法时页面整个搬过去，搜索词、分类、看到哪和填了一半的内容都还在 */
@Composable
internal fun CarFrame(wide: Boolean, content: FocusRequester, page: @Composable (Modifier) -> Unit, player: @Composable (Modifier) -> Unit) {
    val moved = rememberMoved<Modifier> { page(it.focusRequester(content).focusGroup()) }
    if (wide) {
        Row(Modifier.contentFirst(content).fillMaxSize().padding(start = 12.dp, top = 8.dp, bottom = 10.dp)) {
            player(Modifier)
            moved(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Column(Modifier.contentFirst(content).fillMaxSize().padding(top = 8.dp)) {
            moved(Modifier.weight(1f).fillMaxWidth())
            player(Modifier)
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

/** 左边的播放器占窗口的 [share]，再窄也放得下所有按钮 */
@Composable
internal fun carPlayerWidth(buttons: CarButtonSizes, share: Float, max: Dp): Dp {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { (window.width * share).toDp() }.coerceIn(buttons.paneWidth, max)
}

private val ViewShift = 36.dp

@Composable
private fun CarLyrics(song: SongItem?, modifier: Modifier) =
    BigPlayerLyrics(rememberBigLyrics(song), LyricSizeSp, modifier.padding(horizontal = 24.dp))

private const val LyricSizeSp = 30f

@Composable
private fun CarContent(navigation: CarNavigation, pages: BigPageStates, entry: BigPageEntry, modifier: Modifier) {
    val environment = navigation.environment
    val navigator = environment.navigator
    val bar = remember { FocusRequester() }
    BigBackHandler(enabled = !navigation.canGoBack && navigator.section != navigator.start) { navigator.select(navigator.start) }
    BigBackHandler(enabled = navigation.canGoBack, onBack = navigation::back)
    Column(modifier.onPreviewKeyEvent(entry::onKey)) {
        CarTabs(
            sections = navigator.sections,
            section = navigator.section.takeIf { navigation.view == CarView.Pages },
            canGoBack = navigation.canGoBack,
            requester = bar,
            onBack = navigation::back,
            onSelect = {
                navigation.onView(CarView.Pages)
                navigator.select(it)
            },
            onDrive = navigation.onDrive,
            movedByUser = entry::barByUser,
            modifier = Modifier.onFocusChanged { entry.onBarFocus(it.hasFocus) }
        )
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
            when (navigation.view) {
                CarView.Pages -> BigPageHost(navigator, bar, entry, 0, { environment.panels.content != null }, Modifier.fillMaxSize(), pages) {
                    BigPageContent(it, navigation.state)
                }
                // 歌词和队列从播放器那边出来
                CarView.Lyrics -> CarLyrics(navigation.state.visual.song, Modifier.fillMaxSize().bigAppear(fromX = -ViewShift))
                CarView.Queue -> Column(Modifier.fillMaxSize().bigAppear(fromX = -ViewShift).padding(horizontal = 12.dp), verticalArrangement = Arrangement.Top) {
                    BigQueuePanel(onPlay = PlayerManager::playFromQueue)
                }
            }
        }
    }
}
