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


import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
    Row(
        modifier = modifier
            .background(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (source) {
            PlaybackSourceType.NETEASE -> {
                Icon(
                    painter = painterResource(id = CoreCommonR.drawable.ic_netease_cloud_music),
                    contentDescription = stringResource(CoreCommonR.string.cd_netease),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(CoreCommonR.string.nowplaying_netease_cloud),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            PlaybackSourceType.BILIBILI -> {
                Icon(
                    painter = painterResource(id = CoreCommonR.drawable.ic_bilibili),
                    contentDescription = stringResource(CoreCommonR.string.cd_bilibili),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(CoreCommonR.string.nowplaying_bilibili),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            PlaybackSourceType.YOUTUBE_MUSIC -> {
                Icon(
                    painter = painterResource(id = CoreCommonR.drawable.ic_youtube),
                    contentDescription = stringResource(CoreCommonR.string.common_youtube),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(CoreCommonR.string.nowplaying_youtube_music),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            PlaybackSourceType.SUBSONIC -> {
                Icon(imageVector = Icons.Outlined.LibraryMusic,
                    contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(CoreCommonR.string.server_source),
                    style = MaterialTheme.typography.labelSmall)
            }
            PlaybackSourceType.MOD -> {
                Icon(imageVector = modIcon ?: Icons.Outlined.Extension,
                    contentDescription = null, modifier = Modifier.size(16.dp))
                Text(modName ?: stringResource(CoreCommonR.string.mod_source),
                    // 名字由模组作者起，可能很长，不能盖住封面
                    modifier = Modifier.widthIn(max = 160.dp),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PlaybackSourceType.LOCAL -> {
                Icon(
                    imageVector = Icons.Outlined.LibraryMusic,
                    contentDescription = stringResource(CoreCommonR.string.local_files),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(CoreCommonR.string.local_files),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
