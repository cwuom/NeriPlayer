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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.podcast.NeteasePodcastDetailViewModel
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import java.text.SimpleDateFormat
import java.util.Locale

/** 网易云播客电台详情：电台信息、订阅与节目列表。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeteasePodcastDetailScreen(
    radio: NeteasePodcastRadio,
    onBack: () -> Unit,
    onSongClick: (List<NeteasePodcastProgram>, Int) -> Unit,
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    val cookies by AppContainer.neteaseCookieRepo.cookieFlow.collectAsState(
        initial = AppContainer.neteaseCookieRepo.getCookiesOnce()
    )
    val session = cookies["MUSIC_U"]?.takeIf { it.isNotBlank() }
    val vm: NeteasePodcastDetailViewModel = viewModel(
        key = "netease_podcast_detail_${radio.id}_${session.orEmpty()}",
        factory = viewModelFactory {
            initializer {
                NeteasePodcastDetailViewModel(context.applicationContext as Application)
            }
        }
    )
    val ui by vm.uiState.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(vm, radio.id, offlineMode) {
        vm.start(radio, offlineMode)
    }
    LaunchedEffect(vm, listState) {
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
        TopAppBar(
            title = {
                Text(
                    text = ui.radio?.name ?: radio.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
            }
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 8.dp,
                end = 8.dp,
                top = 4.dp,
                bottom = 8.dp + LocalMiniPlayerHeight.current
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "podcast_detail_header") {
                PodcastDetailHeader(
                    radio = ui.radio ?: radio,
                    programs = ui.programs,
                    subscribed = ui.subscribed,
                    subscribing = ui.subscribing,
                    loadingAll = ui.loadingMore,
                    offlineMode = offlineMode,
                    onSubscribe = { vm.setSubscribed(ui.subscribed.not()) },
                    onPlayAll = { vm.loadAllPrograms { programs -> onSongClick(programs, 0) } }
                )
            }
            if (ui.programs.isNotEmpty()) {
                item(key = "podcast_detail_episodes_header") {
                    Text(
                        text = stringResource(
                            CoreCommonR.string.podcast_episodes
                        ) + " · " + ui.programs.size,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                    )
                }
                items(items = ui.programs, key = { "program:${it.id}" }) { program ->
                    PodcastProgramRow(
                        program = program,
                        offlineMode = offlineMode,
                        onClick = {
                            vm.cancelPlayAll()
                            onSongClick(ui.programs, ui.programs.indexOf(program).coerceAtLeast(0))
                        }
                    )
                }
            }
            if (ui.loading || ui.loadingMore) {
                item(key = "podcast_detail_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                }
            }
            if (ui.error != null) {
                item(key = "podcast_detail_error") {
                    PodcastMessage(
                        text = ui.error.orEmpty(),
                        actionLabel = stringResource(CoreCommonR.string.podcast_retry),
                        onAction = if (ui.programs.isEmpty()) vm::retry else vm::loadMore
                    )
                }
            }
        }
    }
}

@Composable
private fun PodcastDetailHeader(
    radio: NeteasePodcastRadio,
    programs: List<NeteasePodcastProgram>,
    subscribed: Boolean,
    subscribing: Boolean,
    loadingAll: Boolean,
    offlineMode: Boolean,
    onSubscribe: () -> Unit,
    onPlayAll: () -> Unit
) {
    val context = LocalContext.current
    Card(
        shape = neriRoundedShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val request = remember(context, radio.coverUrl, offlineMode) {
                    offlineCachedImageRequest(
                        context = context,
                        data = radio.coverUrl,
                        sizePx = 320,
                        offlineMode = offlineMode
                    )
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(104.dp)
                        .clip(neriRoundedShape(10.dp))
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = radio.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            radio.creatorName.takeIf { it.isNotBlank() },
                            radio.category
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(
                            CoreCommonR.string.podcast_program_count_format,
                            radio.programCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (radio.subCount > 0L) {
                        Text(
                            text = stringResource(
                                CoreCommonR.string.podcast_sub_count_format,
                                formatPlayCount(context, radio.subCount)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            val description = radio.description
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPlayAll,
                    enabled = programs.isNotEmpty() && !loadingAll,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(CoreCommonR.string.podcast_play_all))
                }
                OutlinedButton(
                    onClick = onSubscribe,
                    enabled = !subscribing && !offlineMode,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        stringResource(
                            if (subscribed) CoreCommonR.string.podcast_unsubscribe
                            else CoreCommonR.string.podcast_subscribe
                        )
                    )
                }
            }
        }
    }
}

@Composable
internal fun PodcastProgramRow(
    program: NeteasePodcastProgram,
    offlineMode: Boolean,
    onClick: () -> Unit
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
            headlineContent = {
                Text(program.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
            supportingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (program.publishTimeMs > 0L) {
                        Text(
                            text = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                                .format(java.util.Date(program.publishTimeMs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (program.durationMs > 0L) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatDuration(program.durationMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (program.listenerCount > 0L) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatPlayCount(context, program.listenerCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                val request = remember(context, program.coverUrl, offlineMode) {
                    offlineCachedImageRequest(
                        context = context,
                        data = program.coverUrl,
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
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        )
    }
}
