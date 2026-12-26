package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPage
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.focus.focusRing
import moe.ouom.neriplayer.ui.screen.mod.page.ModPageOpener
import moe.ouom.neriplayer.ui.screen.mod.page.ModPagePane
import moe.ouom.neriplayer.ui.screen.mod.page.PageActions
import moe.ouom.neriplayer.ui.screen.mod.page.rememberModPage
import moe.ouom.neriplayer.ui.screen.mod.page.shown

/** 模组自己的一页，内容和手机上是同一份。里面的控件本来给手指用，套上焦点框以后遥控器也看得出停在哪 */
@Composable
internal fun BigModPage(link: ModPageLink) {
    val screen = LocalBigScreen.current
    val page = rememberModPage(link)
    val state = page.shown()
    LaunchedEffect(state.finished) { if (state.finished) screen.navigator.back() }
    Column(Modifier.fillMaxSize().padding(top = BigMetrics.top)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = BigMetrics.edge), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BigLine(state.title, BigText.section, Modifier.weight(1f), scrolling = true)
                Row(Modifier.focusRing(), verticalAlignment = Alignment.CenterVertically) { PageActions(page, shown = 3) }
                BigIconButton(Icons.Rounded.Refresh, stringResource(CoreCommonR.string.action_refresh), page::refresh, size = 42.dp)
            }
        }
        ModPagePane(page, rememberLazyListState(), screen.offlineMode, Modifier.weight(1f).focusRing(), refreshing = page.pulling)
    }
}

/** 模组要打开自己的一页时放进现在这一栏。[uncover] 把盖在上面的播放页收起来 */
@Composable
internal fun BigModPages(environment: BigEnvironment, uncover: () -> Unit) = ModPageOpener { link ->
    environment.panels.close()
    uncover()
    environment.navigator.open(BigPage.Mod(link))
}
