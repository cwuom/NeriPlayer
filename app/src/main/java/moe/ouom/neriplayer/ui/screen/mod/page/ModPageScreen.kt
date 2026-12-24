package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox
import moe.ouom.neriplayer.ui.component.navigation.NeriLargeTopAppBar
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.mod.source.ModRefreshLine
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.PageUse
import moe.ouom.neriplayer.ui.viewmodel.mod.modFailureText

/** 看得见的时候才让脚本定时更新，切到别的标签或者退到后台就停下 */
@Composable
internal fun rememberModPage(
    link: ModPageLink, active: Boolean = true, mods: AppMods = AppContainer.mods, use: PageUse = PageUse.Page
): ModPageViewModel {
    val page = viewModel(key = "mod-${use.name.lowercase()}:${link.encode()}") { ModPageViewModel(link, mods, use) }
    val onScreen = LocalPageOnScreen.current && active
    val viewer = remember { Any() }
    LifecycleStartEffect(page, onScreen) {
        page.setShown(viewer, onScreen)
        onStopOrDispose { page.setShown(viewer, false) }
    }
    return page
}

/** 页面现在的样子。换了账号就是另一份，换过去的那一帧也不会先画上一个账号的 */
@Composable
internal fun ModPageViewModel.shown(): ModPageState = state.let { flow -> key(flow) { flow.collectAsStateWithLifecycle().value } }

/** 单独打开的一个模组页面 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModPageScreen(link: ModPageLink, onBack: () -> Unit, offlineMode: Boolean, mods: AppMods = AppContainer.mods) {
    val page = rememberModPage(link, mods = mods)
    val state = page.shown()
    LaunchedEffect(state.finished) { if (state.finished) onBack() }
    val listState = rememberLazyListState()
    val barState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        barState, snapAnimationSpec = null,
        canScroll = { shouldAllowCollapsingTopAppBar(listState.canScrollForward, listState.canScrollBackward, barState.collapsedFraction) }
    )
    Scaffold(
        Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            NeriLargeTopAppBar(
                title = { Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    HapticIconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(CoreCommonR.string.action_back)) }
                },
                actions = { PageActions(page, shown = 3) },
                modifier = Modifier.scrollToTopOnTitleBarTap { scrollMainTabToTop(barState) { listState.scrollToTopForReselect() } },
                scrollBehavior = scrollBehavior
            )
        }
    ) { inner ->
        PullToRefreshBox(
            page.pulling, page::refresh, Modifier.fillMaxSize().padding(inner), enabled = barState.collapsedFraction <= 0.01f
        ) { ModPagePane(page, listState, offlineMode) }
    }
}

/** 页面自己的动作。单独打开时在标题栏，当标签用时和刷新排在一起 */
@Composable
internal fun RowScope.PageActions(page: ModPageViewModel, shown: Int) {
    val state = page.shown()
    val buttons = state.actions.filter { it.action != null }
    ModIconActions(buttons.map { ModIconAction(it.title, it.icon, enabled = it.enabled) { it.action?.let(page::act) } }, shown)
}

private enum class PagePhase { Gone, Waiting, Failed, Ready }

private fun phaseOf(available: Boolean, state: ModPageState): PagePhase = when {
    !available -> PagePhase.Gone
    state.ready -> PagePhase.Ready
    state.error != null -> PagePhase.Failed
    else -> PagePhase.Waiting
}

/** 页面的内容，不带标题。标签里的页面直接用它，[refreshing] 时在顶上画一条进度 */
@Composable
internal fun ModPagePane(
    page: ModPageViewModel, listState: LazyListState, offlineMode: Boolean, modifier: Modifier = Modifier, refreshing: Boolean = false, top: Dp = 4.dp
) {
    val state = page.shown()
    val snackbar = remember { SnackbarHostState() }
    Box(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            // 换到另一个标签的页面，或者换了账号时从头画，正在输入的文字这些不能带过去
            key(page.link.encode(), page.state) { PageContent(page, state, listState, snackbar, offlineMode, top) }
        }
        ModRefreshLine(refreshing)
        NeriSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter), bottomPadding = LocalMiniPlayerHeight.current)
    }
}

@Composable
private fun PageContent(
    page: ModPageViewModel, state: ModPageState, listState: LazyListState, snackbar: SnackbarHostState, offlineMode: Boolean, top: Dp
) = Crossfade(phaseOf(page.available, state), animationSpec = tween(PHASE_MILLIS, easing = NeriMotion.Emphasized), label = "page") { phase ->
    when (phase) {
        PagePhase.Gone -> PageMessage(stringResource(CoreCommonR.string.mod_page_gone), "", Icons.Outlined.Extension, padding = 72.dp)
        PagePhase.Waiting -> Box(Modifier.fillMaxSize().padding(bottom = LocalMiniPlayerHeight.current), Alignment.Center) {
            if (rememberSlow(busy = true)) CircularProgressIndicator()
        }
        PagePhase.Failed -> PageFailure(state, page)
        PagePhase.Ready -> PageList(page, state, listState, snackbar, offlineMode, top)
    }
}

@Composable
private fun PageFailure(state: ModPageState, page: ModPageViewModel) {
    val error = state.error ?: return
    PageMessage(
        stringResource(CoreCommonR.string.mod_page_failed), modFailureText(error, CoreCommonR.string.mod_browse_failed).asString(),
        Icons.Outlined.CloudOff, padding = 72.dp
    ) { MiuixSettingsTextButton(page::retry) { Text(stringResource(CoreCommonR.string.server_retry)) } }
}

@Composable
private fun PageList(
    page: ModPageViewModel, state: ModPageState, listState: LazyListState, snackbar: SnackbarHostState, offlineMode: Boolean, top: Dp
) = BoxWithConstraints(Modifier.fillMaxSize().modContent(page.link.modId), contentAlignment = Alignment.TopCenter) {
    val inset = page.inset ?: PageInset
    val slots = remember(state.blocks) { pageSlots(state.blocks) }
    val scene = rememberPageScene(page, state.blocks, minOf(maxWidth, PageMaxWidth), snackbar, offlineMode, listState, inset)
    CompositionLocalProvider(LocalPageInset provides inset) { LazyColumn(
        Modifier.widthIn(max = PageMaxWidth).fillMaxSize(), listState,
        contentPadding = PaddingValues(top = top, bottom = LocalMiniPlayerHeight.current + 24.dp)
    ) {
        state.error?.let { error ->
            item(key = "error", contentType = "error") {
                MiuixSettingsInlineMessage(
                    modFailureText(error, CoreCommonR.string.mod_browse_failed).asString(), isSuccess = false,
                    modifier = Modifier.padding(horizontal = inset, vertical = 8.dp), onClose = page::dismissError
                )
            }
        }
        pageBlocks(slots, scene)
    } }
}

private const val PHASE_MILLIS = 180
