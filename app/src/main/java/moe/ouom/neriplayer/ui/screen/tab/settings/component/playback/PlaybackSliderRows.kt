package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component/PlaybackSliderRows
 * Updated: 2026/3/23
 */

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SurroundSound
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.MAX_PLAYBACK_VOLUME_BALANCE
import moe.ouom.neriplayer.data.model.playback.MIN_PLAYBACK_VOLUME_BALANCE
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackVolumeBalance
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget

@Composable
internal fun VolumeBalanceSliderListItem(
    balance: Float,
    onBalanceChange: (Float) -> Unit
) {
    val normalizedBalance = normalizePlaybackVolumeBalance(balance)
    var pendingBalance by remember { mutableFloatStateOf(normalizedBalance) }

    LaunchedEffect(normalizedBalance) {
        if ((pendingBalance - normalizedBalance).absoluteValue > 0.01f) {
            pendingBalance = normalizedBalance
        }
    }

    ListItem(
        modifier = Modifier.settingsHighlightTarget("setting:playback_volume_balance"),
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_playback_volume_balance)) },
        supportingContent = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = volumeBalanceLabel(pendingBalance),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = pendingBalance,
                    onValueChange = { pendingBalance = it },
                    onValueChangeFinished = {
                        onBalanceChange(normalizePlaybackVolumeBalance(pendingBalance))
                    },
                    valueRange = MIN_PLAYBACK_VOLUME_BALANCE..MAX_PLAYBACK_VOLUME_BALANCE,
                    steps = 39
                )
            }
        },
        leadingContent = {
            SettingIcon(
                key = "playback_volume_balance",
                painter = rememberVectorPainter(Icons.Outlined.SurroundSound),
                contentDescription = stringResource(CoreCommonR.string.settings_playback_volume_balance)
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun volumeBalanceLabel(balance: Float): String {
    val normalizedBalance = normalizePlaybackVolumeBalance(balance)
    val percent = (normalizedBalance.absoluteValue * 100f).roundToInt()
    return when {
        percent == 0 -> stringResource(CoreCommonR.string.settings_playback_volume_balance_center)
        normalizedBalance < 0f -> stringResource(
            CoreCommonR.string.settings_playback_volume_balance_left,
            percent
        )
        else -> stringResource(CoreCommonR.string.settings_playback_volume_balance_right, percent)
    }
}

@Composable
internal fun DurationSliderListItem(
    title: String,
    durationMs: Long,
    onDurationChange: (Long) -> Unit
) {
    val durationSeconds = durationMs / 1000f
    var pendingDurationSeconds by remember { mutableFloatStateOf(durationSeconds) }

    LaunchedEffect(durationMs) {
        if ((pendingDurationSeconds - durationSeconds).absoluteValue > 0.01f) {
            pendingDurationSeconds = durationSeconds
        }
    }

    ListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(
                        CoreCommonR.string.settings_playback_fade_duration_value,
                        pendingDurationSeconds
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = pendingDurationSeconds,
                    onValueChange = { pendingDurationSeconds = it },
                    onValueChangeFinished = {
                        onDurationChange((pendingDurationSeconds * 1000f).roundToLong())
                    },
                    valueRange = 0f..3f,
                    steps = 29
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
