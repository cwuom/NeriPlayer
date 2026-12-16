package moe.ouom.neriplayer.core.roaming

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.roaming/NeteaseRoamingBindings
 * Created: 2026/12/16
 */

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlaybackUserNotice
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode
import moe.ouom.neriplayer.platform.netease.recommend.getRoamingSongs
import moe.ouom.neriplayer.ui.viewmodel.tab.ApiCodeException
import moe.ouom.neriplayer.ui.viewmodel.tab.parseNeteaseHomeSongs

private const val TAG = "NERI-Roaming"
private const val NETEASE_CODE_REQUIRES_LOGIN = 301

internal object PlayerManagerRoamingPort : RoamingPlayerPort {
    override val queue: StateFlow<List<SongItem>> get() = PlayerManager.currentQueueFlow
    override val currentSong: StateFlow<SongItem?> get() = PlayerManager.currentSongFlow

    override val pendingStartConfirmation: StateFlow<Any?>
        get() = PlayerManager.usbExclusiveLoudPlaybackConfirmationFlow

    override fun accountKey(): String? = AppContainer.neteaseClient.commentCacheSessionKey()

    override fun suspendConflictingModes(): () -> Unit {
        if (PlayerManager.heartbeatModeFlow.value != HeartbeatMode.OFF) {
            // 心动模式会往当前歌后面插自己的歌，和电台的队列互相打架
            PlayerManager.setHeartbeatMode(HeartbeatMode.OFF, userInitiated = false)
        }
        // 电台按"当前歌后面还剩几首"决定何时补歌，随机播放下这个数不成立
        if (!PlayerManager.shuffleModeFlow.value) return {}
        PlayerManager.setShuffle(false)
        // 用户中途自己又打开了随机，就不用再还
        return { if (!PlayerManager.shuffleModeFlow.value) PlayerManager.setShuffle(true) }
    }

    override fun play(songs: List<SongItem>) = PlayerManager.playPlaylist(songs, 0)

    override fun append(songs: List<SongItem>) = songs.forEach(PlayerManager::addToQueueEnd)
}

/** 全应用共用一个漫游电台：首页卡片和播放页入口看到的是同一份状态 */
internal object NeteaseRoaming {
    val station: NeteaseRoamingStation by lazy {
        NeteaseRoamingStation(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            port = PlayerManagerRoamingPort,
            fetchBatch = ::fetchNeteaseRoamingBatch,
            onFailure = { failure, error ->
                NPLogger.w(TAG, "roaming failed: $failure, error=${error?.message}")
                PlaybackUserNotice.show(
                    neteaseRoamingFailureMessage(AppContainer.applicationContext, failure, error)
                )
            }
        )
    }
}

private suspend fun fetchNeteaseRoamingBatch(mode: NeteaseRoamingMode): List<SongItem> =
    withContext(Dispatchers.IO) {
        parseNeteaseHomeSongs(AppContainer.neteaseClient.getRoamingSongs(mode))
    }

internal fun neteaseRoamingFailureMessage(
    context: Context,
    failure: NeteaseRoamingFailure,
    error: Throwable?
): String = when {
    failure == NeteaseRoamingFailure.EMPTY -> context.getString(CoreCommonR.string.roaming_failed_empty)
    error is ApiCodeException && error.code == NETEASE_CODE_REQUIRES_LOGIN ->
        context.getString(CoreCommonR.string.roaming_failed_login)
    else -> context.getString(
        CoreCommonR.string.roaming_failed_generic,
        error?.message ?: error?.javaClass?.simpleName.orEmpty()
    )
}
