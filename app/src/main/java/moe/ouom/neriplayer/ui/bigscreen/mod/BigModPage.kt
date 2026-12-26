package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.bigKeyboardPadding
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPage
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.focus.focusRing
import moe.ouom.neriplayer.ui.component.focus.keyScrollBelow
import moe.ouom.neriplayer.ui.component.focus.keyScrollPastEnds
import moe.ouom.neriplayer.ui.screen.mod.page.ModLinkScreen
import moe.ouom.neriplayer.ui.screen.mod.page.ModPageOpener
import moe.ouom.neriplayer.ui.screen.mod.page.ModPagePane
import moe.ouom.neriplayer.ui.screen.mod.page.OpenedInSource
import moe.ouom.neriplayer.ui.screen.mod.page.PageActions
import moe.ouom.neriplayer.ui.screen.mod.page.openedInSource
import moe.ouom.neriplayer.ui.screen.mod.page.rememberModPage
import moe.ouom.neriplayer.ui.screen.mod.page.shown
import moe.ouom.neriplayer.ui.screen.mod.source.shownMods

/** 模组自己的一页，内容和手机上是同一份。歌手和分区没有大屏幕的样子，也用手机上的 */
@Composable
internal fun BigModPage(link: ModPageLink) {
    val screen = LocalBigScreen.current
    val leave = { screen.navigator.back(); Unit }
    if (link.target.isNative) return Box(Modifier.fillMaxSize().padding(top = BigMetrics.top).focusRing()) { ModLinkScreen(link, leave, screen.offlineMode) }
    BigModPane(link, BigMetrics.edge, Modifier.padding(top = BigMetrics.top), onFinished = leave)
}

/** 里面的控件本来给手指用，套上焦点框以后遥控器也看得出停在哪。[edge] 是标题左边留的空，[onFinished] 在页面自己要求关掉时用 */
@Composable
internal fun BigModPane(link: ModPageLink, edge: Dp, modifier: Modifier = Modifier, onFinished: () -> Unit = {}) {
    val page = rememberModPage(link, mods = shownMods)
    val state = page.shown()
    LaunchedEffect(state.finished) { if (state.finished) onFinished() }
    val list = rememberLazyListState()
    val body = remember { FocusRequester() }
    Column(modifier.fillMaxSize().bigKeyboardPadding()) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Row(
                Modifier.fillMaxWidth().padding(start = edge, end = BigMetrics.edge).keyScrollBelow(list, body),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BigLine(state.title, BigText.section, Modifier.weight(1f), scrolling = true)
                Row(Modifier.focusRing(), verticalAlignment = Alignment.CenterVertically) { PageActions(page, shown = 3) }
                BigIconButton(Icons.Rounded.Refresh, stringResource(CoreCommonR.string.action_refresh), page::refresh, size = 42.dp)
            }
        }
        ModPagePane(
            page, list, LocalBigScreen.current.offlineMode,
            Modifier.weight(1f).focusRing().keyScrollPastEnds(list, first = true).focusRequester(body).focusGroup(), refreshing = page.pulling
        )
    }
}

/** 模组要打开的那一页放进现在这一栏。[uncover] 把盖在上面的播放页收起来 */
@Composable
internal fun BigModPages(environment: BigEnvironment, uncover: () -> Unit) = ModPageOpener { link ->
    environment.panels.close()
    uncover()
    environment.navigator.open(bigPageOf(link, AppContainer.mods.catalog))
}

/** 音源里的歌单和专辑由应用来画，和从媒体库点进去的一样 */
internal fun bigPageOf(link: ModPageLink, catalog: ModCatalog): BigPage = when (val opened = if (link.target.isNative) openedInSource(link, catalog) else null) {
    is OpenedInSource.Playlist -> BigPage.Songs(BigCollection.ModList(opened.playlist))
    is OpenedInSource.Album -> BigPage.Songs(BigCollection.ModRecord(opened.album))
    else -> BigPage.Mod(link)
}
