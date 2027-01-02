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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlaybackUserNotice
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode
import moe.ouom.neriplayer.platform.netease.recommend.getRoamingSongs
import moe.ouom.neriplayer.ui.viewmodel.tab.ApiCodeException
import moe.ouom.neriplayer.ui.viewmodel.tab.parseNeteaseHomeSongs
import moe.ouom.neriplayer.ui.i18n.describeFailure

private const val TAG = "NERI-Roaming"
private const val NETEASE_CODE_REQUIRES_LOGIN = 301

internal object PlayerManagerRoamingPort : RoamingPlayerPort {
    override val queue: StateFlow<List<SongItem>> get() = PlayerManager.currentQueueFlow
    override val currentSong: StateFlow<SongItem?> get() = PlayerManager.currentSongFlow

    override val pendingStartConfirmation: StateFlow<Any?>
        get() = PlayerManager.usbExclusiveLoudPlaybackConfirmationFlow

    override val dislikes: PlaybackDislikes? get() = PlaybackDislikes.installed

    override fun accountKey(): String? = AppContainer.neteaseCookieRepo.getActiveAccountIdOnce()

    override val accountChangeEvents: Flow<Unit>
        get() = AppContainer.neteaseCookieRepo.activeAccountIdFlow.map { Unit }

    override fun turnOffHeartbeat() {
        if (PlayerManager.heartbeatModeFlow.value == HeartbeatMode.OFF) return
        PlayerManager.setHeartbeatMode(HeartbeatMode.OFF, userInitiated = false)
    }

    override fun play(songs: List<SongItem>) = PlayerManager.playPlaylist(songs, 0)

    override fun append(songs: List<SongItem>): Boolean {
        val before = queue.value
        songs.forEach(PlayerManager::addToQueueEnd)
        // 局域网房间要等房主那边加好，队列过一会儿才变
        return PlayerScriptPort.queueIsRemote || queue.value !== before
    }
}

/** 全应用共用一个漫游电台：首页卡片和播放页入口看到的是同一份状态 */
internal object NeteaseRoaming {
    val station: NeteaseRoamingStation by lazy {
        NeteaseRoamingStation(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            port = PlayerManagerRoamingPort,
            fetchBatch = ::fetchNeteaseRoamingBatch,
            onFailure = { _, failure, error ->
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
    failure == NeteaseRoamingFailure.ALL_DISLIKED -> context.getString(CoreCommonR.string.roaming_failed_disliked)
    failure == NeteaseRoamingFailure.NOT_PLAYED -> context.getString(CoreCommonR.string.roaming_failed_not_played)
    error is ApiCodeException && error.code == NETEASE_CODE_REQUIRES_LOGIN ->
        context.getString(CoreCommonR.string.roaming_failed_login)
    else -> context.getString(
        CoreCommonR.string.roaming_failed_generic,
        error?.let(context.resources::describeFailure).orEmpty()
    )
}
