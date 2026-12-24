package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.i18n.failureReason
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.tab.home.homeGridSpec
import moe.ouom.neriplayer.ui.screen.tab.home.isHomeTabletLayout
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource

/** 首页播客小模块的完整列表 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePodcastListScreen(
    source: HomePodcastSource,
    onBack: () -> Unit,
    onOpen: (NeteasePodcastRadio) -> Unit,
    gridState: LazyGridState,
    offlineMode: Boolean,
    load: suspend (HomePodcastSource) -> List<NeteasePodcastRadio> = { it.load(AppContainer.neteasePodcastRepo) }
) {
    var radios by remember(source) { mutableStateOf<List<NeteasePodcastRadio>>(emptyList()) }
    var loading by remember(source) { mutableStateOf(!offlineMode) }
    var error by remember(source) { mutableStateOf<UiText?>(null) }
    var attempt by remember(source) { mutableIntStateOf(0) }
    LaunchedEffect(source, attempt, offlineMode) {
        loading = !offlineMode
        error = null
        if (offlineMode) return@LaunchedEffect
        runCatchingNonCancellation { load(source) }.onSuccess { radios = it }.onFailure { error = failureReason(it) }
        loading = false
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(source.titleRes)) },
            navigationIcon = {
                HapticIconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(CoreCommonR.string.cd_back))
                }
            },
            modifier = Modifier.scrollToTopOnTitleBarTap { gridState.scrollToTopForReselect() },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
        )
        PullToRefreshBox(
            isRefreshing = loading && radios.isNotEmpty(),
            onRefresh = { if (!offlineMode) attempt++ },
            modifier = Modifier.fillMaxSize()
        ) {
            val failure = error
            when {
                failure != null -> PodcastError(failure.asString()) { attempt++ }
                radios.isNotEmpty() -> PodcastGrid(radios, gridState, offlineMode, onOpen)
                loading -> PodcastLoading()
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
private fun PodcastGrid(
    radios: List<NeteasePodcastRadio>, gridState: LazyGridState, offlineMode: Boolean, onOpen: (NeteasePodcastRadio) -> Unit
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
        items(radios, key = { it.id }) { radio -> PodcastCard(radio, offlineMode, { onOpen(radio) }) }
    }
}
