package moe.ouom.neriplayer.ui.component.playback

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
 *
 * File: moe.ouom.neriplayer.ui.component/PlaybackSourceBadge
 * Updated: 2026/3/23
 */


import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR

enum class PlaybackSourceType {
    NETEASE,
    BILIBILI,
    YOUTUBE_MUSIC,
    LOCAL,
    SUBSONIC,
    MOD
}

@Composable
fun PlaybackSourceBadge(
    source: PlaybackSourceType,
    modifier: Modifier = Modifier,
    modName: String? = null,
    modIcon: ImageVector? = null
) {
    val shownModName = modName.takeIf { source == PlaybackSourceType.MOD }
    Row(
        modifier = modifier
            .background(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = playbackSourceIcon(source, modIcon),
            contentDescription = shownModName ?: stringResource(playbackSourceDescription(source)),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = shownModName ?: stringResource(playbackSourceLabel(source)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.hideWhenTooWide().padding(start = 6.dp)
                // 模组名由作者起，可能很长，不能盖住封面
                .then(if (shownModName != null) Modifier.widthIn(max = 160.dp) else Modifier)
        )
    }
}

@Composable
private fun playbackSourceIcon(source: PlaybackSourceType, modIcon: ImageVector?): Painter = when (source) {
    PlaybackSourceType.NETEASE -> painterResource(CoreCommonR.drawable.ic_netease_cloud_music)
    PlaybackSourceType.BILIBILI -> painterResource(CoreCommonR.drawable.ic_bilibili)
    PlaybackSourceType.YOUTUBE_MUSIC -> painterResource(CoreCommonR.drawable.ic_youtube)
    PlaybackSourceType.LOCAL -> rememberVectorPainter(Icons.Outlined.LibraryMusic)
    PlaybackSourceType.SUBSONIC -> rememberVectorPainter(Icons.Outlined.Dns)
    PlaybackSourceType.MOD -> rememberVectorPainter(modIcon ?: Icons.Outlined.Extension)
}

@StringRes
private fun playbackSourceDescription(source: PlaybackSourceType): Int = when (source) {
    PlaybackSourceType.NETEASE -> CoreCommonR.string.cd_netease
    PlaybackSourceType.BILIBILI -> CoreCommonR.string.cd_bilibili
    PlaybackSourceType.YOUTUBE_MUSIC -> CoreCommonR.string.common_youtube
    else -> playbackSourceLabel(source)
}

@StringRes
private fun playbackSourceLabel(source: PlaybackSourceType): Int = when (source) {
    PlaybackSourceType.NETEASE -> CoreCommonR.string.nowplaying_netease_cloud
    PlaybackSourceType.BILIBILI -> CoreCommonR.string.nowplaying_bilibili
    PlaybackSourceType.YOUTUBE_MUSIC -> CoreCommonR.string.nowplaying_youtube_music
    PlaybackSourceType.LOCAL -> CoreCommonR.string.local_files
    PlaybackSourceType.SUBSONIC -> CoreCommonR.string.server_source
    PlaybackSourceType.MOD -> CoreCommonR.string.mod_source
}

/** 小封面放不下整行文字时只留图标，不把文字挤成竖排 */
private fun Modifier.hideWhenTooWide(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    if (placeable.width > constraints.maxWidth) {
        layout(0, 0) {}
    } else {
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
}
