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
     * 关掉心动模式：它会往当前歌后面插自己的歌，和电台抢同一个队列。
     * 电台的歌真的进了队列之后才调用，开播被拒或被取消时不动用户的设置。
     *
     * 随机播放不用管：播放器打开随机时是直接重排队列，下一首永远是队列里的下一项，
     * 补的歌照样接在队尾，"后面还剩几首"也照样算得准
     */
    fun turnOffHeartbeat()
    fun play(songs: List<SongItem>)
    fun append(songs: List<SongItem>)
}

/** [mode] 为 null 表示电台没在播；[starting] 只在开播取第一批歌期间为 true */
data class RoamingState<Mode : Any>(
    val mode: Mode? = null,
    val starting: Boolean = false
)

typealias NeteaseRoamingState = RoamingState<NeteaseRoamingMode>
internal typealias NeteaseRoamingStation = RoamingStation<NeteaseRoamingMode>

internal enum class NeteaseRoamingFailure {
    START_FAILED,
    EMPTY,

    /** 歌取到了，但播放器没有换上这批歌 */
    NOT_PLAYED
}

/**
 * 电台：选定一个模式后持续播放，队列快见底时自动补歌。私人漫游和模组音源的电台都用它。
 *
 * 电台不接管播放器，只是往普通队列里放歌并盯着队列：用户换了别的歌单播放，
 * 队列里就不再以电台歌为主，电台随即自己停下，不会往别人的队列里塞歌。
 *
 * 取歌要走网络，回来时队列或账号可能已经换了。所以每次往播放器写之前都要核对：
 * 队列还是发请求时的那个、账号也没变，否则这批歌作废。
 * [accountOf] 给出一个模式用的是哪个账号，平时就是播放器那边的
 */
internal class RoamingStation<Mode : Any>(
    private val scope: CoroutineScope,
    private val port: RoamingPlayerPort,
    private val fetchBatch: suspend (Mode) -> List<SongItem>,
    private val onFailure: (NeteaseRoamingFailure, Throwable?) -> Unit = { _, _ -> },
    private val accountOf: (Mode) -> String? = { port.accountKey() }
) {
    private val stateFlow = MutableStateFlow(RoamingState<Mode>())
    val state: StateFlow<RoamingState<Mode>> = stateFlow.asStateFlow()

    /** 一次选定的场景，连同它放进队列的歌 */
    private class Session<Mode : Any>(val mode: Mode, val account: String?) {
        /** 用来判断队列是否还归这个场景、以及给新一批去重 */
        val songIds = LinkedHashSet<Long>()
    }

    private sealed interface OpenResult {
        data object Opened : OpenResult

        /** 用户在这期间改了主意：换了队列、换了账号，或者在确认弹窗里选了不播 */
        data object Superseded : OpenResult
        data class Failed(val failure: NeteaseRoamingFailure, val error: Throwable? = null) : OpenResult
    }

    private var job: Job? = null

    /** 歌已经进了队列、正在补歌的场景；新场景真正开播之前一直是旧的那个 */
    private var playing: Session<Mode>? = null

    fun start(mode: Mode) {
        job?.cancel()
        val next = Session(mode, accountOf(mode))
        stateFlow.value = RoamingState(mode = mode, starting = true)
        job = scope.launch {
            val result = open(next)
            // 新场景没开起来时，旧场景的歌多半还在放，接着给它补歌，别让它放完就停
            val current = if (result == OpenResult.Opened) next else playing?.takeIf(::isStillPlaying)
            show(current)
            if (result is OpenResult.Failed) onFailure(result.failure, result.error)
            if (current != null) follow(current)
        }
    }

    fun stop() = stopExcept { false }

    /** 新场景还没开播就停下时，歌还在放的旧场景只要 [keep] 认它就接着补歌 */
    fun stopExcept(keep: (Mode) -> Boolean) {
        job?.cancel()
        val kept = playing?.takeIf { keep(it.mode) && isStillPlaying(it) }
        show(kept)
        job = kept?.let { scope.launch { follow(it) } }
    }

    /** 别的场景正在开播时，[drop] 认的旧场景不再等着接回来 */
    fun forget(drop: (Mode) -> Boolean) {
        if (stateFlow.value.starting && playing?.let { drop(it.mode) } == true) playing = null
    }

    private suspend fun follow(session: Session<Mode>) {
        keepQueueFilled(session)
        show(null)
    }

    private fun show(session: Session<Mode>?) {
        playing = session
        stateFlow.value = RoamingState(mode = session?.mode)
    }

    /** 取第一批歌并交给播放器，等队列真的换成这批歌才算开播 */
    private suspend fun open(session: Session<Mode>): OpenResult {
        val queueAtRequest = port.queue.value
        val songs = try {
            // 拿到第一批就开播，不等队列凑满：后面的歌由 keepQueueFilled 边放边补
            collectNewSongs(session, target = 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return OpenResult.Failed(NeteaseRoamingFailure.START_FAILED, error)
        }
        if (songs.isEmpty()) return OpenResult.Failed(NeteaseRoamingFailure.EMPTY)
        // 取歌期间用户已经改播别的，或者退出、换了账号：不能再拿这批歌盖掉现在的队列
        if (!sameSongs(port.queue.value, queueAtRequest) || accountOf(session.mode) != session.account) {
            return OpenResult.Superseded
        }
        port.play(songs)
        val result = awaitHandoff(session)
        if (result == OpenResult.Opened) port.turnOffHeartbeat()
        return result
    }

    /**
     * play() 之后队列要过一会儿才换成电台的歌，等到交接完成才算开播。
     * 播放器在等用户确认时不计超时：用户确认后这批歌照样会开播，电台得还在。
     */
    private suspend fun awaitHandoff(session: Session<Mode>): OpenResult {
        var askedUser = false
        while (true) {
            val (handedOff, _) = withTimeoutOrNull(ROAMING_QUEUE_HANDOFF_TIMEOUT_MS) {
                combine(port.queue, port.pendingStartConfirmation) { queue, pending ->
                    ownsQueue(session, queue) to (pending != null)
                }.first { (owned, asking) -> owned || asking }
            } ?: return if (askedUser) OpenResult.Superseded else OpenResult.Failed(NeteaseRoamingFailure.NOT_PLAYED)
            if (handedOff) return OpenResult.Opened
            askedUser = true
            port.pendingStartConfirmation.first { it == null }
        }
    }

    private suspend fun keepQueueFilled(session: Session<Mode>) {
        // 补歌失败后同一首歌上不再重试，等切到下一首再试，免得弱网下连续打接口
        var refillBlockedAtSongId: Long? = null
        combine(port.queue, port.currentSong, ::Pair).first { (queue, current) ->
            if (!isStillPlaying(session, queue)) return@first true
            val currentId = current?.id
            if (currentId == null || currentId == refillBlockedAtSongId) return@first false
            if (remainingAfter(queue, currentId) <= ROAMING_REFILL_THRESHOLD) {
                val added = runCatching { collectNewSongs(session, target = 1) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                // 退出或换了账号：这批是上一个账号的推荐，电台到此为止
                if (accountOf(session.mode) != session.account) return@first true
                when {
                    added.isEmpty() -> refillBlockedAtSongId = currentId
                    // 这批歌是给发请求时的队列取的。取歌期间队列变了就作废，
                    // 也不算放过，之后还能再取到
                    !sameSongs(port.queue.value, queue) -> added.forEach { session.songIds.remove(it.id) }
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

    private fun isStillPlaying(session: Session<Mode>): Boolean = isStillPlaying(session, port.queue.value)

    private fun isStillPlaying(session: Session<Mode>, queue: List<SongItem>): Boolean =
        ownsQueue(session, queue) && accountOf(session.mode) == session.account

    /** 队列里电台的歌占多数才算还归电台；用户手动加减几首歌不会让电台停掉 */
    private fun ownsQueue(session: Session<Mode>, queue: List<SongItem>): Boolean {
        if (queue.isEmpty()) return false
        return queue.count { it.id in session.songIds } * 2 > queue.size
    }

    private fun remainingAfter(queue: List<SongItem>, currentId: Long): Int {
        val index = queue.indexOfFirst { it.id == currentId }
        return if (index < 0) Int.MAX_VALUE else queue.lastIndex - index
    }

    /** 取歌直到凑够 [target] 首没放过的；凑不够就把已有的返回 */
    private suspend fun collectNewSongs(session: Session<Mode>, target: Int): List<SongItem> {
        val collected = ArrayList<SongItem>()
        repeat(ROAMING_MAX_FETCH_ROUNDS) {
            if (collected.size >= target) return collected
            fetchBatch(session.mode).forEach { song ->
                if (session.songIds.add(song.id)) collected += song
            }
        }
        return collected
    }
}
