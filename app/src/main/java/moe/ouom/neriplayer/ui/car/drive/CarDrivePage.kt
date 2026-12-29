package moe.ouom.neriplayer.ui.car.drive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionSource
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionPlayRequest
import moe.ouom.neriplayer.ui.bigscreen.collection.rememberBigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigPageTitle
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomeShelf
import moe.ouom.neriplayer.ui.bigscreen.home.BigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.home.bigRecentShelf
import moe.ouom.neriplayer.ui.bigscreen.home.rememberBigHomeLibrary
import moe.ouom.neriplayer.ui.bigscreen.home.rememberBigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.bigscreen.search.rememberBigVoice
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting

private val TileMinWidth = 260.dp
private val TileGap = 12.dp
private val HeaderHeight = 64.dp
private val LeaveHeight = 56.dp
private val LeaveMinWidth = 112.dp

/** 点一下就放的歌单和语音点歌；说过话以后换成找到的歌 */
@Composable
internal fun CarDrivePage(lists: List<BigLibraryItem>, playing: Boolean, mode: CarDriveMode, modifier: Modifier) {
    val screen = LocalBigScreen.current
    var question by remember { mutableStateOf<CarVoiceQuestion?>(null) }
    val listen = rememberBigVoice { question = CarVoiceQuestion(it, CollectionPlayRequest(screen)) }
    val asked = question
    BigBackHandler(enabled = asked != null) { question = null }
    Column(modifier.padding(horizontal = 12.dp)) {
        CarDriveHeader(
            title = asked?.words ?: stringResource(AppR.string.car_drive),
            onBack = if (asked != null) ({ question = null }) else null,
            onLeave = if (mode.locked) null else mode::leave
        )
        if (asked != null) key(asked) { CarVoicePage(asked, listen) } else CarDriveLibrary(lists, playing, listen)
    }
}

/** 车在动的时候没有退出按钮 */
@Composable
internal fun CarDriveHeader(title: String, onBack: (() -> Unit)?, onLeave: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().height(HeaderHeight), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
) {
    if (onBack != null) BigIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CoreCommonR.string.action_back), onBack, size = HeaderHeight)
    BigPageTitle(title, Modifier.weight(1f).padding(start = if (onBack == null) 8.dp else 0.dp))
    if (onLeave != null) BigButton(stringResource(AppR.string.car_drive_leave), onLeave, Modifier.height(LeaveHeight).widthIn(min = LeaveMinWidth), focusKey = "leave")
}

@Composable
internal fun rememberCarDriveLists(state: BigAppState): List<BigLibraryItem> {
    val screen = LocalBigScreen.current
    val recent = remember(state.usage, state.modules, screen.context) {
        if (state.modules.showContinue) bigRecentShelf(state.usage.entries, screen.context, state.podcastEnabled) else null
    } as? BigHomeShelf.Collections
    val order = remember { CarTileOrder() }
    return order.arrange(carDriveTiles(recent?.items.orEmpty(), rememberBigHomeLibrary(screen.offlineMode), rememberLocalOnlySetting()), state.usage.isLoaded)
}

@Composable
private fun CarDriveLibrary(lists: List<BigLibraryItem>, playing: Boolean, listen: (() -> Unit)?) {
    // 没有歌在放时，随机播放的大按钮和提示都在播放器那边
    val quick = rememberBigQuickPlay().takeIf { playing }
    val screen = LocalBigScreen.current
    val starting = remember(screen) { CarStarting(screen) }
    starting.Load()
    CarDriveTiles(listen, quick, lists, starting, showEmpty = playing && quick == null && lists.isEmpty())
}

/** 点了哪个歌单，正在取还是没取到。取的时候又点了别的歌单、随机播放或语音，就只管后点的那个 */
@Stable
internal class CarStarting(
    private val screen: BigEnvironment,
    private val find: @Composable (BigCollection) -> BigCollectionSource = { rememberBigCollection(it, screen.offlineMode) }
) {
    private class Wanted(val collection: BigCollection, val request: CollectionPlayRequest)

    private var wanted by mutableStateOf<Wanted?>(null)
    private var failedKey by mutableStateOf<String?>(null)

    /** 正在取、而且后来没有点别的 */
    private val loading: Wanted? get() = wanted?.takeIf { it.request.isCurrent() }

    fun start(next: BigLibraryItem) {
        // 还在取的再点一次，不用从头来
        if (busy(next)) return
        failedKey = null
        wanted = Wanted(next.collection, CollectionPlayRequest(screen))
    }

    private fun onDone(done: Wanted, started: Boolean) {
        if (wanted !== done) return
        if (!started) failedKey = done.collection.key
        wanted = null
    }

    fun busy(tile: BigLibraryItem): Boolean = loading?.collection?.key == tile.collection.key

    fun failed(tile: BigLibraryItem): Boolean = failedKey == tile.collection.key

    @Composable
    fun Load() {
        val current = loading ?: return
        current.request.CancelOnControl { if (wanted === current) wanted = null }
        key(current) { CarStartCollection(current.collection, current.request, find) { onDone(current, it) } }
    }
}

@Composable
internal fun CarDriveTiles(
    listen: (() -> Unit)?, quick: BigQuickPlay?, tiles: List<BigLibraryItem>, starting: CarStarting, showEmpty: Boolean
) = CarDriveGrid {
    if (listen != null) item(key = "voice") { CarDriveVoiceTile(listen) }
    items(tiles, key = { it.collection.key }) { tile ->
        CarDriveTile(
            text = tile.collection.title,
            detail = if (starting.failed(tile)) stringResource(CoreCommonR.string.action_retry) else null,
            onClick = { starting.start(tile) },
            focusKey = tile.collection.key,
            busy = starting.busy(tile)
        ) { CarDriveCoverPicture(tile.coverUrl?.invoke() ?: tile.collection.coverUrl) }
    }
    // 开始放歌以后才有，排在最后就不会把前面的歌单往下挤
    if (quick != null) item(key = "shuffle") {
        val screen = LocalBigScreen.current
        CarDriveTile(stringResource(quick.labelRes), { screen.playShuffled(quick.songs) }, focusKey = "shuffle") { CarDriveIcon(Icons.Rounded.Shuffle) }
    }
    if (showEmpty) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
        Text(
            stringResource(AppR.string.car_drive_empty), style = CarDriveTitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 20.dp)
        )
    }
}

@Composable
private fun CarVoicePage(question: CarVoiceQuestion, listen: (() -> Unit)?) {
    val answer = rememberCarVoiceAnswer(question)
    CarDriveGrid {
        if (listen != null) item(key = "voice") { CarDriveVoiceTile(listen, busy = answer.searching) }
        carVoiceSongs(answer)
        if (answer.songs.isEmpty() && !answer.searching) item(key = "nothing", span = { GridItemSpan(maxLineSpan) }) {
            CarVoiceNothing(question, answer.failed)
        }
    }
}

@Composable
private fun CarDriveVoiceTile(listen: () -> Unit, busy: Boolean = false) = CarDriveTile(
    stringResource(AppR.string.car_drive_say), listen, focusKey = "voice", busy = busy, colors = BigSurfaceDefaults.accent()
) { CarDriveIcon(Icons.Rounded.Mic) }

@Composable
private fun CarDriveGrid(content: LazyGridScope.() -> Unit) = LazyVerticalGrid(
    columns = GridCells.Adaptive(TileMinWidth),
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
    horizontalArrangement = Arrangement.spacedBy(TileGap),
    verticalArrangement = Arrangement.spacedBy(TileGap),
    content = content
)
