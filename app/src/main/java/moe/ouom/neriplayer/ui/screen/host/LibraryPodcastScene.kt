package moe.ouom.neriplayer.ui.screen.host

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

import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.screen.podcast.NeteasePodcastDetailScreen
import moe.ouom.neriplayer.ui.screen.podcast.NeteasePodcastDiscoverScreen

/** 媒体库里的播客发现页与详情页，集中承载播客导航，避免宿主函数继续膨胀。 */
@Composable
internal fun LibraryPodcastScene(
    item: LibrarySelectedItem,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int, String?) -> Unit,
    openRadio: (NeteasePodcastRadio) -> Unit,
    offlineMode: Boolean
) {
    when (item) {
        is LibrarySelectedItem.NeteasePodcastDiscover -> NeteasePodcastDiscoverScreen(
            onBack = onBack,
            onRadioClick = openRadio,
            onProgramClick = { programs, index ->
                onSongClick(programs.map { it.toSongItem() }, index, null)
            },
            offlineMode = offlineMode
        )
        is LibrarySelectedItem.NeteasePodcast -> NeteasePodcastDetailScreen(
            radio = item.radio,
            onBack = onBack,
            onSongClick = { programs, index ->
                onSongClick(programs.map { it.toSongItem() }, index, null)
            },
            offlineMode = offlineMode
        )
        else -> Unit
    }
}

/** 媒体库网易云播客分类的两个入口回调。 */
internal fun libraryPodcastCallbacks(
    hasSelectedDetail: () -> Boolean,
    captureScroll: () -> Unit,
    open: (LibrarySelectedItem) -> Unit
): Pair<(NeteasePodcastRadio) -> Unit, () -> Unit> {
    val onPodcastClick: (NeteasePodcastRadio) -> Unit = { radio ->
        if (!hasSelectedDetail()) {
            captureScroll()
            open(LibrarySelectedItem.NeteasePodcast(radio))
        }
    }
    val onDiscoverClick: () -> Unit = {
        if (!hasSelectedDetail()) {
            captureScroll()
            open(LibrarySelectedItem.NeteasePodcastDiscover)
        }
    }
    return onPodcastClick to onDiscoverClick
}
