package moe.ouom.neriplayer.ui.screen.podcast

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.podcast.NeteasePodcastDiscoverUiState
import moe.ouom.neriplayer.ui.viewmodel.podcast.NeteasePodcastDiscoverViewModel
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 网易云播客发现页：分类、推荐、热门与搜索，点击电台进入详情。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeteasePodcastDiscoverScreen(
    onBack: () -> Unit,
    onRadioClick: (NeteasePodcastRadio) -> Unit,
    onProgramClick: (List<NeteasePodcastProgram>, Int) -> Unit,
    offlineMode: Boolean = false,
    showTitle: Boolean = true,
    listState: LazyListState = rememberLazyListState()
) {
    val context = LocalContext.current
    val vm: NeteasePodcastDiscoverViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                NeteasePodcastDiscoverViewModel(context.applicationContext as Application)
            }
        }
    )
    val ui by vm.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm, offlineMode) {
        vm.start(offlineMode)
    }
    LaunchedEffect(listState) {
        val state = listState
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { lastIndex ->
                if (
                    lastIndex != null &&
                    lastIndex >= state.layoutInfo.totalItemsCount - 3 &&
                    vm.uiState.value.error == null
                ) {
                    vm.loadMore()
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (showTitle) {
            TopAppBar(
                title = { Text(stringResource(CoreCommonR.string.podcast_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refresh() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                    }
                }
            )
        }
        OutlinedTextField(
            value = ui.searchQuery,
            onValueChange = { vm.search(it) },
            placeholder = { Text(stringResource(CoreCommonR.string.podcast_search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )
        Box(modifier = Modifier.weight(1f)) {
            if (ui.offlineMode) {
                PodcastMessage(stringResource(CoreCommonR.string.podcast_offline))
            } else if (ui.searchQuery.isNotBlank()) {
                PodcastSearchResults(
                    ui = ui,
                    onRadioClick = onRadioClick,
                    onProgramClick = onProgramClick,
                    onRetry = { vm.search(ui.searchQuery) }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp + LocalMiniPlayerHeight.current
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item(key = "podcast_categories") {
                        PodcastCategoryRow(
                            categories = ui.categories,
                            selectedCategory = ui.selectedCategory,
                            onSelect = vm::selectCategory
                        )
                    }
                    if (ui.recommended.isNotEmpty()) {
                        item(key = "podcast_recommended") {
                            PodcastRecommendedRow(
                                radios = ui.recommended,
                                onClick = onRadioClick,
                                offlineMode = offlineMode
                            )
                        }
                    }
                    if (ui.hotRadios.isNotEmpty()) {
                        item(key = "podcast_hot_header") {
                            Text(
                                text = stringResource(CoreCommonR.string.podcast_hot),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                            )
                        }
                        items(items = ui.hotRadios, key = { "hot:${it.id}" }) { radio ->
                            PodcastRadioRow(
                                radio = radio,
                                subscribed = ui.subscribed.any { it.id == radio.id },
                                offlineMode = offlineMode,
                                onClick = { onRadioClick(radio) },
                                onSubscribe = { next ->
                                    scope.launch { vm.setSubscribed(radio, next) }
                                }
                            )
                        }
                    }
                    if (ui.loading || ui.loadingMore) {
                        item(key = "podcast_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                    if (ui.error != null) {
                        item(key = "podcast_error") {
                            PodcastMessage(
                                text = ui.error.orEmpty(),
                                actionLabel = stringResource(CoreCommonR.string.podcast_retry),
                                onAction = if (ui.hotRadios.isEmpty()) vm::refresh else vm::loadMore
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PodcastCategoryRow(
    categories: List<NeteasePodcastCategory>,
    selectedCategory: String?,
    onSelect: (String?) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "all") {
            FilterChip(
                selected = selectedCategory == null,
                onClick = { onSelect(null) },
                label = { Text(stringResource(CoreCommonR.string.podcast_category_all)) }
            )
        }
        items(items = categories, key = { it.id }) { category ->
            FilterChip(
                selected = selectedCategory == category.name,
                onClick = { onSelect(category.name) },
                label = { Text(category.name) }
            )
        }
    }
}

@Composable
private fun PodcastRecommendedRow(
    radios: List<NeteasePodcastRadio>,
    onClick: (NeteasePodcastRadio) -> Unit,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    Column {
        Text(
            text = stringResource(CoreCommonR.string.podcast_recommended),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(items = radios, key = { "rec:${it.id}" }) { radio ->
                Card(
                    shape = neriRoundedShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier
                        .width(136.dp)
                        .clickable { onClick(radio) }
                ) {
                    Column(modifier = Modifier.padding(6.dp)) {
                        val request = remember(context, radio.coverUrl, offlineMode) {
                            offlineCachedImageRequest(
                                context = context,
                                data = radio.coverUrl,
                                sizePx = 256,
                                offlineMode = offlineMode
                            )
                        }
                        AsyncImage(
                            model = request,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(124.dp)
                                .clip(neriRoundedShape(8.dp))
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = radio.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = radio.creatorName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PodcastRadioRow(
    radio: NeteasePodcastRadio,
    subscribed: Boolean,
    offlineMode: Boolean,
    onClick: () -> Unit,
    onSubscribe: ((Boolean) -> Unit)? = null,
    unreadCount: Int = 0
) {
    val context = LocalContext.current
    Card(
        shape = neriRoundedShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(neriRoundedShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        ListItem(
            headlineContent = { Text(radio.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column {
                    Text(
                        text = listOfNotNull(
                            radio.creatorName.takeIf { it.isNotBlank() },
                            stringResource(
                                CoreCommonR.string.podcast_program_count_format,
                                radio.programCount
                            )
                        ).joinToString(" · "),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val rcmdText = radio.rcmdText
                    if (rcmdText != null) {
                        Text(
                            text = rcmdText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            },
            trailingContent = {
                if (onSubscribe != null) {
                    TextButton(onClick = { onSubscribe(!subscribed) }) {
                        Text(
                            stringResource(
                                if (subscribed) CoreCommonR.string.podcast_unsubscribe
                                else CoreCommonR.string.podcast_subscribe
                            )
                        )
                    }
                } else if (unreadCount > 0) {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ) {
                        Text(if (unreadCount > 99) "99+" else unreadCount.toString())
                    }
                } else if (radio.subCount > 0L) {
                    Text(
                        text = formatPlayCount(context, radio.subCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                val request = remember(context, radio.coverUrl, offlineMode) {
                    offlineCachedImageRequest(
                        context = context,
                        data = radio.coverUrl,
                        sizePx = 192,
                        offlineMode = offlineMode
                    )
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(neriRoundedShape(8.dp))
                )
            }
        )
    }
}

@Composable
private fun PodcastSearchResults(
    ui: NeteasePodcastDiscoverUiState,
    onRadioClick: (NeteasePodcastRadio) -> Unit,
    onProgramClick: (List<NeteasePodcastProgram>, Int) -> Unit,
    onRetry: () -> Unit
) {
    val offlineMode = ui.offlineMode
    LazyColumn(
        contentPadding = PaddingValues(
            start = 8.dp,
            end = 8.dp,
            top = 8.dp,
            bottom = 8.dp + LocalMiniPlayerHeight.current
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (ui.searching && ui.searchRadios.isEmpty() && ui.searchPrograms.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
        }
        if (ui.searchRadios.isNotEmpty()) {
            item(key = "podcast_search_radios") {
                Text(
                    text = stringResource(CoreCommonR.string.podcast_search_radios),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                )
            }
            items(items = ui.searchRadios, key = { "sr:${it.id}" }) { radio ->
                PodcastRadioRow(
                    radio = radio,
                    subscribed = ui.subscribed.any { it.id == radio.id },
                    offlineMode = offlineMode,
                    onClick = { onRadioClick(radio) }
                )
            }
        }
        if (ui.searchPrograms.isNotEmpty()) {
            item(key = "podcast_search_programs") {
                HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
                Text(
                    text = stringResource(CoreCommonR.string.podcast_search_programs),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                )
            }
            items(items = ui.searchPrograms, key = { "sp:${it.id}" }) { program ->
                PodcastProgramRow(
                    program = program,
                    offlineMode = offlineMode,
                    onClick = { onProgramClick(listOf(program), 0) }
                )
            }
        }
        if (!ui.searching && ui.searchError != null) {
            item(key = "podcast_search_error") {
                PodcastMessage(
                    text = ui.searchError.orEmpty(),
                    actionLabel = stringResource(CoreCommonR.string.podcast_retry),
                    onAction = onRetry
                )
            }
        }
        if (!ui.searching && ui.searchError == null &&
            ui.searchRadios.isEmpty() && ui.searchPrograms.isEmpty()
        ) {
            item { PodcastMessage(stringResource(CoreCommonR.string.podcast_no_results)) }
        }
    }
}

@Composable
internal fun PodcastMessage(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}
