package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.page.ModBarButtons
import moe.ouom.neriplayer.ui.screen.mod.page.ModPagePane
import moe.ouom.neriplayer.ui.screen.mod.page.PageActions
import moe.ouom.neriplayer.ui.screen.mod.page.PageInset
import moe.ouom.neriplayer.ui.screen.mod.page.PageMaxWidth
import moe.ouom.neriplayer.ui.screen.mod.page.PageMessage
import moe.ouom.neriplayer.ui.screen.mod.page.rememberModPage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.PageUse
import moe.ouom.neriplayer.ui.viewmodel.mod.modFailureText
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP

/**
 * 模组的页面当首页用。标题栏、边距和下拉刷新都和应用自己的首页一样
 *
 * 脚本说这一页做完了也不管，首页没有上一层可以回去
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeModPage(owner: HomeOwner, stage: HomeStageState, offlineMode: Boolean, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val mods = LocalSongMenuMods.current ?: return
    val link = owner.page ?: return
    val page = rememberModPage(link, mods = mods, use = PageUse.Home)
    val state by page.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val bar = rememberTopAppBarState()
    val toTop = rememberHomeScroller(stage, list, bar)
    val giveBack = rememberHomeReturn(mods, link.modId)
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        bar, snapAnimationSpec = NeriMotion.spring(stiffness = Spring.StiffnessMediumLow),
        canScroll = { shouldAllowCollapsingTopAppBar(list.canScrollForward, list.canScrollBackward, bar.collapsedFraction) }
    )
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP
    BoxWithConstraints(modifier.fillMaxSize()) {
        // 屏幕很宽时内容在中间，标题跟着内容的左边走
        val inset = ((maxWidth - PageMaxWidth) / 2).coerceAtLeast(0.dp) + (page.inset ?: PageInset)
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = if (tablet) 8.dp else 0.dp).nestedScroll(behavior.nestedScrollConnection)) {
            HomeTitleBar(
                title = state.title.ifBlank { stringResource(CoreCommonR.string.app_name) },
                gridSpec = homeGridSpec(isHomeTabletLayout(currentWindowWidthDp()), NeriDesign.isClean), scrollBehavior = behavior,
                actions = {
                    PageActions(page, shown = 2)
                    ModBarButtons(ModBars.HOME)
                    HomeModMenu(owner, page, onOpenSettings, giveBack)
                },
                modifier = Modifier.scrollToTopOnTitleBarTap(toTop), inset = inset
            )
            PullToRefreshBox(page.pulling, page::refresh, Modifier.fillMaxWidth().weight(1f), enabled = bar.collapsedFraction <= 0.01f) {
                Crossfade(state.error.takeIf { !state.ready && page.available }, animationSpec = NeriMotion.smooth(), label = "home page") { error ->
                    if (error == null) ModPagePane(page, list, offlineMode, top = 12.dp) else HomeModFailure(owner, error, page::retry, giveBack)
                }
            }
        }
    }
}

/** 再点一次首页标签时由外面来滚，标题栏一起展开 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberHomeScroller(stage: HomeStageState, list: LazyListState, bar: TopAppBarState): suspend () -> Unit {
    val scroll: suspend () -> Unit = remember(list, bar) { { scrollMainTabToTop(bar) { list.scrollToTopForReselect() } } }
    DisposableEffect(stage, scroll) {
        stage.scroller = scroll
        // 换成另一个模组时新的一页先登记，旧的一页后离开
        onDispose { if (stage.scroller === scroll) stage.scroller = null }
    }
    return scroll
}

/** 用回应用自己的首页。点错了当场就能撤销，以后也可以在设置里再选它 */
@Composable
private fun rememberHomeReturn(mods: AppMods, modId: String): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    return {
        val desk = mods.manager.homeDesk
        desk.choose(null)
        AppFeedback.showWithAction(
            context, resources.getString(CoreCommonR.string.mod_home_returned, resources.getString(CoreCommonR.string.settings_page_home_start)),
            resources.getString(CoreCommonR.string.mod_editor_undo)
        ) { desk.choose(modId) }
    }
}

/** 换掉首页的是谁、怎么回到原来的，点一下就看得到。模组改不到这里的文字 */
@Composable
private fun HomeModMenu(owner: HomeOwner, page: ModPageViewModel, onOpenSettings: () -> Unit, onReturn: () -> Unit) = OriginalAppText {
    val source = stringResource(CoreCommonR.string.mod_home_from, owner.manifest.name)
    var open by remember { mutableStateOf(false) }
    val item: @Composable (String, ImageVector, () -> Unit) -> Unit = { title, icon, onClick ->
        DropdownMenuItem(
            text = { Text(title) }, leadingIcon = { Icon(icon, contentDescription = null) },
            onClick = {
                open = false
                onClick()
            }
        )
    }
    Box {
        HapticIconButton({ open = true }, Modifier.semantics { contentDescription = source }) { ModAvatar(owner.manifest, 28.dp) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Text(
                source, Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            item(stringResource(CoreCommonR.string.server_refresh), Icons.Outlined.Refresh, page::refresh)
            item(stringResource(CoreCommonR.string.mod_home_settings), Icons.Outlined.Settings, onOpenSettings)
            item(stringResource(CoreCommonR.string.mod_home_own), Icons.Outlined.Home, onReturn)
        }
    }
}

@Composable
private fun HomeModFailure(owner: HomeOwner, error: IOException, onRetry: () -> Unit, onReturn: () -> Unit) = OriginalAppText {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = LocalMiniPlayerHeight.current)) {
        PageMessage(
            stringResource(CoreCommonR.string.mod_home_failed, owner.manifest.name),
            modFailureText(error, CoreCommonR.string.mod_browse_failed).asString(), Icons.Outlined.CloudOff, padding = 56.dp
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                MiuixSettingsButton(onRetry) { Text(stringResource(CoreCommonR.string.server_retry)) }
                MiuixSettingsTextButton(onReturn) { Text(stringResource(CoreCommonR.string.mod_home_own)) }
            }
        }
    }
}
