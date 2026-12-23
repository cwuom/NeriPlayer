package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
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
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.podcast.PodcastRadioRow
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePodcastSource

/** 首页播客栏目的完整列表页。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeteaseHomePodcastListScreen(
    source: NeteaseHomePodcastSource,
    onBack: () -> Unit,
    onPodcastClick: (NeteasePodcastRadio) -> Unit,
    offlineMode: Boolean = false,
    listState: LazyListState = rememberLazyListState()
) {
    val vm: HomeViewModel = viewModel()
    var radios by remember(source) { mutableStateOf<List<NeteasePodcastRadio>>(emptyList()) }
    var subscribedIds by remember(source) { mutableStateOf<Set<Long>>(emptySet()) }
    var loading by remember(source) { mutableStateOf(true) }
    var refreshToken by remember(source) { mutableIntStateOf(0) }
    var errorText by remember(source) { mutableStateOf<String?>(null) }

    LaunchedEffect(source, refreshToken, offlineMode) {
        if (offlineMode) {
            loading = false
            errorText = null
            return@LaunchedEffect
        }
        loading = radios.isEmpty()
        errorText = null
        vm.fetchFullPodcastSection(source)
            .onSuccess { loaded ->
                radios = loaded
                subscribedIds = runCatching {
                    AppContainer.neteasePodcastRepo.subscribedAll()
                        .mapTo(mutableSetOf()) { it.id }
                }.getOrDefault(emptySet())
            }
            .onFailure { error ->
                if (error is CancellationException) throw error
                errorText = error.message
            }
        loading = false
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 8.dp,
                end = 8.dp,
                top = 72.dp,
                bottom = 8.dp + LocalMiniPlayerHeight.current
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(items = radios, key = { it.id }) { radio ->
                PodcastRadioRow(
                    radio = radio,
                    subscribed = radio.id in subscribedIds,
                    offlineMode = offlineMode,
                    onClick = { onPodcastClick(radio) }
                )
            }
        }
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }
        if (errorText != null && radios.isEmpty()) {
            PodcastListError(
                message = errorText.orEmpty(),
                onRetry = { refreshToken += 1 },
                modifier = Modifier.align(Alignment.Center)
            )
        }
        if (offlineMode && radios.isEmpty() && !loading) {
            Text(
                text = stringResource(CoreCommonR.string.podcast_offline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            )
        }
        TopAppBar(
            title = { Text(stringResource(source.titleRes)) },
            navigationIcon = {
                HapticIconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreCommonR.string.cd_back))
                }
            },
            actions = {
                HapticIconButton(onClick = { refreshToken += 1 }, enabled = !offlineMode && !loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(CoreCommonR.string.recommend_refresh))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                scrolledContainerColor = Color.Transparent
            ),
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
}

@Composable
private fun PodcastListError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(CoreCommonR.string.home_section_load_failed, message),
            color = MaterialTheme.colorScheme.error
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(CoreCommonR.string.home_retry_hint))
        }
    }
}
