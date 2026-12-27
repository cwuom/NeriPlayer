package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.tab.home.homeGridSpec
import moe.ouom.neriplayer.ui.screen.tab.home.isHomeTabletLayout
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastListViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastCategorySource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState

/** 首页一排播客的完整列表，或者一个分区 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePodcastListScreen(
    source: PodcastListSource,
    onBack: () -> Unit,
    onOpen: (NeteasePodcastRadio) -> Unit,
    gridState: LazyGridState,
    offlineMode: Boolean,
    vm: HomePodcastListViewModel = viewModel(
        key = "home-podcasts:${source.key}",
        factory = viewModelFactory { initializer { HomePodcastListViewModel(source) } }
    )
) {
    LaunchedEffect(vm, offlineMode) { vm.enter(offlineMode) }
    val list by vm.radios.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(source.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                HapticIconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(CoreCommonR.string.cd_back))
                }
            },
            modifier = Modifier.scrollToTopOnTitleBarTap { gridState.scrollToTopForReselect() },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
        )
        PullToRefreshBox(
            isRefreshing = list.refreshing && list.items.isNotEmpty(),
            onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize()
        ) {
            val failure = list.error
            when {
                list.items.isNotEmpty() -> PodcastGrid(list, gridState, offlineMode, onOpen, vm::loadMore, vm::retry)
                failure != null -> PodcastError(failure.asString(), vm::retry)
                list.loading -> PodcastLoading()
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(if (offlineMode) CoreCommonR.string.home_section_offline_unavailable else CoreCommonR.string.home_section_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PodcastListSource.title(): String = when (this) {
    is HomePodcastSource -> stringResource(titleRes)
    is PodcastCategorySource -> category.name
}

@Composable
private fun PodcastGrid(
    list: PodcastListState<NeteasePodcastRadio>,
    gridState: LazyGridState,
    offlineMode: Boolean,
    onOpen: (NeteasePodcastRadio) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit
) {
    // 与首页网格同一套列宽和间距
    val spec = homeGridSpec(tabletLayout = isHomeTabletLayout(currentWindowWidthDp()), clean = NeriDesign.isClean)
    val inset = spec.pageHorizontalPadding + spec.contentPadding
    LazyVerticalGrid(
        columns = remember(spec) { spec.columns },
        state = gridState,
        contentPadding = PaddingValues(start = inset, end = inset, top = 8.dp, bottom = 24.dp + LocalMiniPlayerHeight.current),
        verticalArrangement = Arrangement.spacedBy(spec.spacing),
        horizontalArrangement = Arrangement.spacedBy(spec.spacing),
        modifier = Modifier.fillMaxSize()
    ) {
        items(list.items, key = { it.id }) { radio -> PodcastCard(radio, offlineMode, { onOpen(radio) }) }
        listEnd(list, offlineMode, onLoadMore, onRetry)
    }
}

/** 列表后面的一项：没取到时可以重试，还有下一页时滚到这里就接着取 */
private fun LazyGridScope.listEnd(
    list: PodcastListState<NeteasePodcastRadio>, offlineMode: Boolean, onLoadMore: () -> Unit, onRetry: () -> Unit
) {
    val wholeRow: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    val error = list.error
    when {
        error != null -> item(key = "podcast-error", span = wholeRow) { PodcastError(error.asString(), onRetry) }
        list.loading && !list.refreshing -> item(key = "podcast-loading", span = wholeRow) { PodcastLoading() }
        list.hasMore && !offlineMode -> item(key = "podcast-more:${list.items.size}", span = wholeRow) {
            LaunchedEffect(list.items.size) { onLoadMore() }
        }
    }
}
