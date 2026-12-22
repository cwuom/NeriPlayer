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
 * File: moe.ouom.neriplayer.ui.component/SleepTimerDialog
 * Created: 2026/1/6
 */

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.Slider
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.theme.neriOutlinedButtonBorder

@Composable
fun SleepTimerDialog(
    onDismiss: () -> Unit
) {
    val timerState by PlayerManager.sleepTimerManager.timerState.collectAsStateWithLifecycle()
    val sleepTimerFinishCurrentOnExpiry by AppContainer.settingsRepo
        .sleepTimerFinishCurrentOnExpiryFlow
        .collectAsStateWithLifecycle(initialValue = false)
    var sliderValue by remember { mutableFloatStateOf(30f) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Timer, contentDescription = null) },
        title = { Text(stringResource(CoreCommonR.string.sleep_timer_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 当前状态显示
                if (timerState.isActive) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = if (NeriDesign.isClean) NeriDesign.tokens.cardShape else CardDefaults.shape,
                        colors = CardDefaults.cardColors(
                            containerColor = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                                else MaterialTheme.colorScheme.primaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text(
                                text = stringResource(CoreCommonR.string.sleep_timer_running),
                                style = MaterialTheme.typography.labelMedium
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            when (timerState.mode) {
                                SleepTimerMode.COUNTDOWN,
                                SleepTimerMode.COUNTDOWN_FINISH_CURRENT -> {
                                    Text(
                                        text = PlayerManager.sleepTimerManager.formatRemainingTime(),
                                        style = MaterialTheme.typography.headlineMedium
                                    )
                                    if (timerState.mode == SleepTimerMode.COUNTDOWN_FINISH_CURRENT) {
                                        Text(
                                            text = stringResource(
                                                CoreCommonR.string.sleep_timer_countdown_finish_current
                                            ),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                                SleepTimerMode.FINISH_CURRENT -> {
                                    Text(
                                        text = stringResource(CoreCommonR.string.sleep_timer_finish_current),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                SleepTimerMode.FINISH_PLAYLIST -> {
                                    Text(
                                        text = stringResource(CoreCommonR.string.sleep_timer_finish_playlist),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // 倒计时滑块
                Text(
                    text = stringResource(CoreCommonR.string.sleep_timer_countdown),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
                )

                Text(
                            text = pluralStringResource(
                                AppR.plurals.sleep_timer_minutes,
                                sliderValue.toInt(),
                                sliderValue.toInt()
                            ),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )

                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = (it / 5f).toInt() * 5f },
                    valueRange = 5f..120f,
                    steps = 22,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(

                    border = neriOutlinedButtonBorder(),
                    onClick = {
                        PlayerManager.sleepTimerManager.startCountdown(
                            minutes = sliderValue.toInt(),
                            finishCurrentOnExpiry = sleepTimerFinishCurrentOnExpiry
                        )
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(CoreCommonR.string.sleep_timer_start_countdown))
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 其他模式
                Text(
                    text = stringResource(CoreCommonR.string.sleep_timer_other_modes),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
                )

                OutlinedButton(

                    border = neriOutlinedButtonBorder(),
                    onClick = {
                        PlayerManager.sleepTimerManager.startFinishCurrent()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.SkipNext,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(CoreCommonR.string.sleep_timer_finish_current))
                }

                OutlinedButton(

                    border = neriOutlinedButtonBorder(),
                    onClick = {
                        PlayerManager.sleepTimerManager.startFinishPlaylist()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(CoreCommonR.string.sleep_timer_finish_playlist))
                }
            }
        },
        confirmButton = {
            if (timerState.isActive) {
                DialogActionTextButton(onClick = {
                    PlayerManager.sleepTimerManager.cancel()
                    onDismiss()
                }) {
                    Text(stringResource(CoreCommonR.string.sleep_timer_cancel))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.sleep_timer_close))
            }
        }
    )
}
