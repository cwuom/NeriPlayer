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
 * File: moe.ouom.neriplayer.core.roaming/NeteaseRoamingStation
 * Created: 2026/12/16
 */

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

/** 当前歌后面只剩这么多首时补下一批 */
internal const val ROAMING_REFILL_THRESHOLD = 2

/** 凑一批歌最多请求几次：接口一次最多回 3 首（游客态只回 1 首），还可能和已有的重复 */
internal const val ROAMING_MAX_FETCH_ROUNDS = 4

private const val ROAMING_QUEUE_HANDOFF_TIMEOUT_MS = 10_000L

/** 漫游电台对播放器的全部依赖，便于在测试里替换 */
internal interface RoamingPlayerPort {
    val queue: StateFlow<List<SongItem>>
    val currentSong: StateFlow<SongItem?>

    /** 关掉会打乱电台顺序的播放模式（随机、心动） */
    fun prepareForStation()
    fun play(songs: List<SongItem>)
    fun append(songs: List<SongItem>)
}

/** [mode] 为 null 表示电台没在播；[starting] 只在开播取第一批歌期间为 true */
data class NeteaseRoamingState(
    val mode: NeteaseRoamingMode? = null,
    val starting: Boolean = false
)

internal enum class NeteaseRoamingFailure { START_FAILED, EMPTY }

/**
 * 私人漫游电台：选定一个模式后持续播放，队列快见底时自动补歌。
 *
 * 电台不接管播放器，只是往普通队列里放歌并盯着队列：用户换了别的歌单播放，
 * 队列里就不再以电台歌为主，电台随即自己停下，不会往别人的队列里塞歌。
 */
internal class NeteaseRoamingStation(
    private val scope: CoroutineScope,
    private val port: RoamingPlayerPort,
    private val fetchBatch: suspend (NeteaseRoamingMode) -> List<SongItem>,
    private val onFailure: (NeteaseRoamingFailure, Throwable?) -> Unit = { _, _ -> }
) {
    private val stateFlow = MutableStateFlow(NeteaseRoamingState())
    val state: StateFlow<NeteaseRoamingState> = stateFlow.asStateFlow()

    private var job: Job? = null

    /** 本次电台放进队列的歌，用来判断队列是否还归电台、以及给新一批去重 */
    private val stationSongIds = LinkedHashSet<Long>()

    fun start(mode: NeteaseRoamingMode) {
        job?.cancel()
        stationSongIds.clear()
        stateFlow.value = NeteaseRoamingState(mode = mode, starting = true)
        job = scope.launch {
            val songs = try {
                // 拿到第一批就开播，不等队列凑满：后面的歌由 keepQueueFilled 边放边补
                collectNewSongs(mode, target = 1)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                finish(NeteaseRoamingFailure.START_FAILED, error)
                return@launch
            }
            if (songs.isEmpty()) {
                finish(NeteaseRoamingFailure.EMPTY, null)
                return@launch
            }
            port.prepareForStation()
            port.play(songs)
            stateFlow.value = NeteaseRoamingState(mode = mode)
            keepQueueFilled(mode)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        stationSongIds.clear()
        stateFlow.value = NeteaseRoamingState()
    }

    private fun finish(failure: NeteaseRoamingFailure?, error: Throwable?) {
        stationSongIds.clear()
        stateFlow.value = NeteaseRoamingState()
        failure?.let { onFailure(it, error) }
    }

    private suspend fun keepQueueFilled(mode: NeteaseRoamingMode) {
        // play() 之后队列要过一会儿才换成电台的歌，先等到交接完成再开始盯
        val handedOff = withTimeoutOrNull(ROAMING_QUEUE_HANDOFF_TIMEOUT_MS) {
            port.queue.first(::ownsQueue)
        }
        if (handedOff == null) {
            finish(null, null)
            return
        }
        // 补歌失败后同一首歌上不再重试，等切到下一首再试，免得弱网下连续打接口
        var refillBlockedAtSongId: Long? = null
        combine(port.queue, port.currentSong, ::Pair).first { (queue, current) ->
            if (!ownsQueue(queue)) return@first true
            val currentId = current?.id
            if (currentId == null || currentId == refillBlockedAtSongId) return@first false
            if (remainingAfter(queue, currentId) <= ROAMING_REFILL_THRESHOLD) {
                val added = runCatching { collectNewSongs(mode, target = 1) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                if (added.isEmpty()) refillBlockedAtSongId = currentId else port.append(added)
            }
            false
        }
        finish(null, null)
    }

    /** 队列里电台的歌占多数才算还归电台；用户手动加减几首歌不会让电台停掉 */
    private fun ownsQueue(queue: List<SongItem>): Boolean {
        if (queue.isEmpty()) return false
        return queue.count { it.id in stationSongIds } * 2 > queue.size
    }

    private fun remainingAfter(queue: List<SongItem>, currentId: Long): Int {
        val index = queue.indexOfFirst { it.id == currentId }
        return if (index < 0) Int.MAX_VALUE else queue.lastIndex - index
    }

    /** 取歌直到凑够 [target] 首没放过的；凑不够就把已有的返回 */
    private suspend fun collectNewSongs(mode: NeteaseRoamingMode, target: Int): List<SongItem> {
        val collected = ArrayList<SongItem>()
        repeat(ROAMING_MAX_FETCH_ROUNDS) {
            if (collected.size >= target) return collected
            fetchBatch(mode).forEach { song ->
                if (stationSongIds.add(song.id)) collected += song
            }
        }
        return collected
    }
}
