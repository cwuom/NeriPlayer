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

    /** 非 null 表示播放器正等用户确认才开播（USB 独占模式的大音量提醒），这段时间不算交接超时 */
    val pendingStartConfirmation: StateFlow<Any?>

    /** 当前网易云账号的标识，退出或换号后会变；未登录为 null */
    fun accountKey(): String?

    /**
     * 关掉会打乱电台顺序的播放模式（随机、心动），返回电台结束时把随机播放还回去的动作。
     * 电台的歌真的进了队列之后才调用，开播被拒或被取消时不动用户的设置
     */
    fun suspendConflictingModes(): () -> Unit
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
 *
 * 取歌要走网络，回来时队列或账号可能已经换了。所以每次往播放器写之前都要核对：
 * 队列还是发请求时的那个、账号也没变，否则这批歌作废。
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

    /** 电台结束时把随机播放还回去；换场景不算结束，所以跨 [start] 保留 */
    private var restoreModes: (() -> Unit)? = null

    fun start(mode: NeteaseRoamingMode) {
        job?.cancel()
        stationSongIds.clear()
        stateFlow.value = NeteaseRoamingState(mode = mode, starting = true)
        val account = port.accountKey()
        val queueAtRequest = port.queue.value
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
            // 取歌期间用户已经改播别的，或者退出、换了账号：不能再拿这批歌盖掉现在的队列
            if (!sameSongs(port.queue.value, queueAtRequest) || port.accountKey() != account) {
                finish(null, null)
                return@launch
            }
            port.play(songs)
            if (awaitHandoff()) {
                val restore = port.suspendConflictingModes()
                if (restoreModes == null) restoreModes = restore
                stateFlow.value = NeteaseRoamingState(mode = mode)
                keepQueueFilled(mode, account)
            }
            finish(null, null)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        finish(null, null)
    }

    private fun finish(failure: NeteaseRoamingFailure?, error: Throwable?) {
        stationSongIds.clear()
        stateFlow.value = NeteaseRoamingState()
        restoreModes?.invoke()
        restoreModes = null
        failure?.let { onFailure(it, error) }
    }

    /**
     * play() 之后队列要过一会儿才换成电台的歌，等到交接完成才算开播。
     * 播放器在等用户确认时不计超时：用户确认后这批歌照样会开播，电台得还在。
     */
    private suspend fun awaitHandoff(): Boolean {
        while (true) {
            val handedOff = withTimeoutOrNull(ROAMING_QUEUE_HANDOFF_TIMEOUT_MS) {
                port.queue.first(::ownsQueue)
            }
            if (handedOff != null) return true
            if (port.pendingStartConfirmation.value == null) return false
            combine(port.queue, port.pendingStartConfirmation) { queue, pending ->
                ownsQueue(queue) || pending == null
            }.first { it }
        }
    }

    private suspend fun keepQueueFilled(mode: NeteaseRoamingMode, account: String?) {
        // 补歌失败后同一首歌上不再重试，等切到下一首再试，免得弱网下连续打接口
        var refillBlockedAtSongId: Long? = null
        combine(port.queue, port.currentSong, ::Pair).first { (queue, current) ->
            if (!ownsQueue(queue) || port.accountKey() != account) return@first true
            val currentId = current?.id
            if (currentId == null || currentId == refillBlockedAtSongId) return@first false
            if (remainingAfter(queue, currentId) <= ROAMING_REFILL_THRESHOLD) {
                val added = runCatching { collectNewSongs(mode, target = 1) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                // 退出或换了账号：这批是上一个账号的推荐，电台到此为止
                if (port.accountKey() != account) return@first true
                when {
                    added.isEmpty() -> refillBlockedAtSongId = currentId
                    // 这批歌是给发请求时的队列取的。取歌期间队列变了就作废，
                    // 也不算放过，之后还能再取到
                    !sameSongs(port.queue.value, queue) -> added.forEach { stationSongIds.remove(it.id) }
                    else -> port.append(added)
                }
            }
            false
        }
    }

    private fun sameSongs(first: List<SongItem>, second: List<SongItem>): Boolean {
        if (first === second) return true
        if (first.size != second.size) return false
        return first.indices.all { first[it].id == second[it].id }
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
