package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.server.ServerBrowseMessage
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryInlineSearchField
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPullToRefresh
import moe.ouom.neriplayer.ui.screen.tab.library.LibrarySecondaryTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastLibraryUiState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastLibraryViewModel

/** 媒体库播客标签的状态。订阅和发现各记各的位置，顶栏跟着正在看的那一个收起 */
@Stable
internal class PodcastTabState(
    private val chosen: MutableState<Boolean?>,
    private val subscriptions: LazyListState,
    private val discover: LazyListState,
    private val library: State<PodcastLibraryUiState>
) {
    val state: PodcastLibraryUiState get() = library.value

    /** 用户没选过时，没登录就直接到发现，不让人先看到一张空页 */
    var discovering: Boolean
        get() = chosen.value ?: !state.signedIn
        set(value) { chosen.value = value }

    val list: LazyListState get() = if (discovering) discover else subscriptions
    val hasUpdates: Boolean get() = state.unread.isNotEmpty()
}

/** 每次看到媒体库都问一遍该不该取订阅，标签上才知道有没有更新。标签页切走以后不会销毁，所以不能只在第一次显示时问 */
@Composable
internal fun rememberPodcastTabState(offlineMode: Boolean, vm: PodcastLibraryViewModel = viewModel()): PodcastTabState {
    LifecycleResumeEffect(vm, offlineMode) {
        vm.enter(offlineMode)
        onPauseOrDispose { }
    }
    // 离线要马上停下没取完的，不等切回媒体库
    LaunchedEffect(vm, offlineMode) { if (offlineMode) vm.enter(offlineMode = true) }
    val chosen = rememberSaveable { mutableStateOf<Boolean?>(null) }
    val subscriptions = rememberLazyListState()
    val discover = rememberLazyListState()
    val library = vm.uiState.collectAsStateWithLifecycle()
    return remember(chosen, subscriptions, discover, library) { PodcastTabState(chosen, subscriptions, discover, library) }
}

/** 媒体库的播客标签：订阅的播客，和发现更多播客 */
@Composable
internal fun PodcastLibraryTab(
    tab: PodcastTabState,
    offlineMode: Boolean,
    canPull: Boolean,
    vm: PodcastLibraryViewModel = viewModel(),
    discover: PodcastDiscoverViewModel = viewModel()
) {
    val hot by discover.hot.collectAsStateWithLifecycle()
    val header: LazyListScope.() -> Unit = {
        item(key = "podcast-tabs") {
            LibrarySecondaryTabs(
                labels = listOf(stringResource(CoreCommonR.string.podcast_subscriptions), stringResource(CoreCommonR.string.podcast_discover)),
                selectedIndex = if (tab.discovering) 1 else 0,
                onSelected = { tab.discovering = it == 1 }
            )
        }
    }
    LibraryPullToRefresh(
        refreshing = if (tab.discovering) hot.refreshing && hot.items.isNotEmpty() else tab.state.refreshing,
        enabled = canPull,
        onRefresh = { if (tab.discovering) discover.refresh() else vm.refresh() }
    ) {
        if (tab.discovering) PodcastDiscoverList(discover, tab.list, offlineMode, header)
        else PodcastSubscriptionList(tab.state, tab.list, offlineMode, vm::refresh, vm::markAllRead, header)
    }
}

@Composable
internal fun PodcastSubscriptionList(
    state: PodcastLibraryUiState,
    listState: LazyListState,
    offlineMode: Boolean,
    onRetry: () -> Unit,
    onMarkAllRead: () -> Unit,
    header: LazyListScope.() -> Unit = {}
) {
    val opener = LocalPodcastOpener.current
    val radios = state.subscriptions.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(radios, query) { filterPodcasts(radios, query) }
    PodcastList(listState) {
        header()
        if (radios.isNotEmpty()) item(key = "podcast-search") {
            LibraryInlineSearchField(query, { query = it }, CoreCommonR.string.podcast_search_subscriptions)
        }
        if (state.unread.isNotEmpty() && query.isBlank()) item(key = "podcast-mark-read") {
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterEnd) {
                MiuixSettingsTextButton(onClick = onMarkAllRead) { Text(stringResource(CoreCommonR.string.podcast_mark_all_read)) }
            }
        }
        items(found, key = { "podcast:${it.id}" }, contentType = { "podcast" }) { radio ->
            PodcastRadioRow(radio, offlineMode, { opener?.open?.invoke(radio) }, unread = state.unread[radio.id] ?: 0)
        }
        subscriptionMessage(state, found.isEmpty(), searching = query.isNotBlank(), offlineMode, onRetry)
    }
}

/** 列表后面的一句话：没登录、离线、出错、没订阅过，或者没有搜到 */
private fun LazyListScope.subscriptionMessage(
    state: PodcastLibraryUiState, empty: Boolean, searching: Boolean, offlineMode: Boolean, onRetry: () -> Unit
) {
    val error = state.error
    when {
        !state.signedIn -> podcastMessage(CoreCommonR.string.podcast_sign_in_hint)
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), onRetry) }
        !empty -> Unit
        searching -> podcastMessage(CoreCommonR.string.podcast_search_empty)
        offlineMode -> podcastMessage(CoreCommonR.string.home_section_offline_unavailable)
        state.subscriptions != null -> podcastMessage(CoreCommonR.string.podcast_subscriptions_empty)
        else -> item(key = "podcast-loading") { PodcastLoading() }
    }
}

internal fun filterPodcasts(radios: List<NeteasePodcastRadio>, query: String): List<NeteasePodcastRadio> {
    val keyword = query.trim()
    return if (keyword.isEmpty()) radios
    else radios.filter { it.name.contains(keyword, ignoreCase = true) || it.creatorName.contains(keyword, ignoreCase = true) }
}

internal val PodcastListInset = 8.dp

@Composable
internal fun PodcastList(state: LazyListState, content: LazyListScope.() -> Unit) = LazyColumn(
    state = state,
    contentPadding = PaddingValues(start = PodcastListInset, end = PodcastListInset, top = 8.dp, bottom = 8.dp + LocalMiniPlayerHeight.current),
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.fillMaxSize(),
    content = content
)

internal fun LazyListScope.podcastMessage(textRes: Int) = item(key = "podcast-message") {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp)
    )
}

@Composable
internal fun PodcastError(message: String, onRetry: () -> Unit) = Column(Modifier.padding(horizontal = 8.dp)) {
    ServerBrowseMessage(message, error = true, onRetry = onRetry)
}
