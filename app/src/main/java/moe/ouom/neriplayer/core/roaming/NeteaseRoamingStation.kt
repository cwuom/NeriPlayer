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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.heartbeat.DislikeScreening
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.policy.NoQueueSkips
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

    /** 「不喜欢」名单，电台不往队列里放名单里的歌。为 null 时不筛 */
    val dislikes: PlaybackDislikes? get() = null

    /** 当前网易云账号的标识，退出或换号后会变；未登录为 null */
    fun accountKey(): String?

    /** 账号切换信号；非 null 时电台会在切换后主动停下，避免继续用旧账号的队列和请求 */
    val accountChangeEvents: Flow<Unit>? get() = null

    /**
     * 关掉心动模式：它会往当前歌后面插自己的歌，和电台抢同一个队列。
     * 电台的歌真的进了队列之后才调用，开播被拒或被取消时不动用户的设置。
     *
     * 随机播放不用管：播放器打开随机时是直接重排队列，下一首永远是队列里的下一项，
     * 补的歌照样接在队尾，"后面还剩几首"也照样算得准
     */
    fun turnOffHeartbeat()
    fun play(songs: List<SongItem>)

    /** 接在队尾。没有加进去时返回 false，一起听时房主可能不让别人加歌 */
    fun append(songs: List<SongItem>): Boolean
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

    /** 歌取到了，但全都在「不喜欢」名单里 */
    ALL_DISLIKED,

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
 * 队列还是发请求时的那个、账号也没变，否则这批歌作废，被名单拦下的也不算跳过。
 * [accountOf] 给出一个模式用的是哪个账号，平时就是播放器那边的
 */
internal class RoamingStation<Mode : Any>(
    private val scope: CoroutineScope,
    private val port: RoamingPlayerPort,
    private val fetchBatch: suspend (Mode) -> List<SongItem>,
    /** 出了问题的是哪个模式：新场景没开起来，旧场景还在补歌时，说的可能是旧的那个 */
    private val onFailure: (Mode, NeteaseRoamingFailure, Throwable?) -> Unit = { _, _, _ -> },
    private val accountOf: (Mode) -> String? = { port.accountKey() }
) {
    private val stateFlow = MutableStateFlow(RoamingState<Mode>())
    val state: StateFlow<RoamingState<Mode>> = stateFlow.asStateFlow()

    /** 一次选定的场景，连同它放进队列的歌 */
    private class Session<Mode : Any>(val mode: Mode, val account: String?) {
        /** 用来判断队列是否还归这个场景、以及给新一批去重 */
        val songIds = LinkedHashSet<Long>()

        /** 补歌失败后同一首歌上不再重试，等切到下一首或名单里有放出来的再试，免得弱网下连续打接口 */
        var refillBlockedAtSongId: Long? = null

        /** 上次补歌取到、却全被名单拦下的歌。其中有放出来的，同一首歌上也值得再试一次，不然只剩一首时再也补不上 */
        var held = emptyList<SongItem>()

        /** 上次补歌没有取成（例如断网）时名单拦着哪些。不知道本来会取到什么，所以放出来任何一首都值得马上再试 */
        var blockedAtFailure: Set<Any>? = null

        /** 上次补歌以后，名单里有没有放出来的。[blocked] 是现在拦着的 */
        fun hasFreed(blocked: Set<Any>, dislikes: PlaybackDislikes?): Boolean =
            held.any { dislikes?.blocks(it) == false } || blockedAtFailure?.let(blocked::containsAll) == false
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
            if (result is OpenResult.Failed) onFailure(mode, result.failure, result.error)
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

    private suspend fun follow(session: Session<Mode>) = coroutineScope {
        val accountWatcher = port.accountChangeEvents?.let { changes ->
            launch {
                changes.collect {
                    if (accountOf(session.mode) != session.account) stop()
                }
            }
        }
        keepQueueFilled(session)
        accountWatcher?.cancel()
        show(null)
    }

    private fun show(session: Session<Mode>?) {
        playing = session
        stateFlow.value = RoamingState(mode = session?.mode)
    }

    /** 取第一批歌并交给播放器，等队列真的换成这批歌才算开播 */
    private suspend fun open(session: Session<Mode>): OpenResult {
        val queueAtRequest = port.queue.value
        val batch = try {
            // 拿到第一批就开播，不等队列凑满：后面的歌由 keepQueueFilled 边放边补
            collectNewSongs(session, target = 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (isOutdated(session, queueAtRequest)) return OpenResult.Superseded
            return OpenResult.Failed(NeteaseRoamingFailure.START_FAILED, error)
        }
        // 不能再拿这批歌盖掉现在的队列
        if (isOutdated(session, queueAtRequest)) return OpenResult.Superseded
        if (batch.songs.isEmpty()) {
            batch.used()
            return OpenResult.Failed(if (batch.disliked) NeteaseRoamingFailure.ALL_DISLIKED else NeteaseRoamingFailure.EMPTY)
        }
        port.play(batch.songs)
        val result = awaitHandoff(session)
        if (result == OpenResult.Opened) {
            batch.used()
            port.turnOffHeartbeat()
        }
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
        // 换场景没换成又接回来时，断网的可以马上再试；被名单拦下的再取还是那些，不能再算一次跳过
        if (session.held.isEmpty()) session.refillBlockedAtSongId = null
        // 播放中把后面的歌标成不喜欢，能放的可能就不够了，所以拦着的歌变了也要重新数
        val dislikeChanges: Flow<Set<Any>> = port.dislikes?.blocked ?: flowOf(emptySet())
        combine(port.queue, port.currentSong, dislikeChanges, ::Triple).first { (queue, current, blocked) ->
            if (!isStillPlaying(session, queue)) return@first true
            val currentId = current?.id
            if (currentId == null || currentId == session.refillBlockedAtSongId && !session.hasFreed(blocked, port.dislikes)) return@first false
            val remaining = remainingAfter(queue, currentId)
            if (remaining <= ROAMING_REFILL_THRESHOLD) {
                val added = runCatching { collectNewSongs(session, target = 1) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                // 退出或换了账号：这批是上一个账号的推荐，电台到此为止
                if (accountOf(session.mode) != session.account) return@first true
                val unchanged = sameSongs(port.queue.value, queue)
                when {
                    added == null || unchanged && added.songs.isEmpty() -> {
                        added?.used()
                        session.refillBlockedAtSongId = currentId
                        session.held = if (added?.disliked == true) added.held else emptyList()
                        session.blockedAtFailure = blocked.takeIf { added == null }
                        // 放完这首就没有了，说一声是名单拦的，不然看着像电台自己停了
                        if (session.held.isNotEmpty() && remaining == 0) onFailure(session.mode, NeteaseRoamingFailure.ALL_DISLIKED, null)
                    }
                    // 这批歌是给发请求时的队列取的。取歌期间队列变了，或者没能加进去，
                    // 就作废，也不算放过，之后还能再取到
                    !unchanged || !port.append(added.songs) -> added.songs.forEach { session.songIds.remove(it.id) }
                    else -> added.used()
                }
            }
            false
        }
    }

    /** 取歌期间用户改播了别的，或者退出、换了账号 */
    private fun isOutdated(session: Session<Mode>, queueAtRequest: List<SongItem>): Boolean =
        !sameSongs(port.queue.value, queueAtRequest) || accountOf(session.mode) != session.account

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
        if (index < 0) return Int.MAX_VALUE
        // 切歌时会跳过的不算数
        return (index + 1..queue.lastIndex).filterNot(port.dislikes?.skipsIn(queue) ?: NoQueueSkips).size
    }

    /** 取歌直到凑够 [target] 首没放过、也不在名单里的；凑不够就把已有的返回 */
    private suspend fun collectNewSongs(session: Session<Mode>, target: Int): NewSongs {
        val batch = NewSongs(port.dislikes)
        val queueAtRequest = port.queue.value
        var lastIds = emptySet<Long>()
        repeat(ROAMING_MAX_FETCH_ROUNDS) {
            // 这批反正要作废时不必再问
            if (batch.songs.size >= target || isOutdated(session, queueAtRequest)) return batch
            val fresh = fetchBatch(session.mode).filter { it.id !in session.songIds }.distinctBy { it.id }
            fresh.forEach { if (batch.offer(it)) session.songIds.add(it.id) }
            // 没放过的又和上一次一样，都被名单拦着：有的音源每次都给同一批，再取也没有别的
            val ids = fresh.mapTo(HashSet()) { it.id }
            if (batch.disliked && ids.isNotEmpty() && ids == lastIds) return batch
            lastIds = ids
        }
        return batch
    }

    /** 取到的一批新歌，已经去掉了 [dislikes] 拦下的 */
    private class NewSongs(private val dislikes: PlaybackDislikes?) {
        private val screening: DislikeScreening? = dislikes?.screen()
        private val allowed = ArrayList<SongItem>()
        val songs: List<SongItem> get() = allowed

        /** 被名单拦下的 */
        val held = ArrayList<SongItem>()

        /** 一首都没剩下，是因为名单 */
        val disliked: Boolean get() = allowed.isEmpty() && held.isNotEmpty()

        fun offer(song: SongItem): Boolean = (screening?.allows(song) != false).also { (if (it) allowed else held) += song }

        /** 结果用上了，这时才算跳过了被拦下的歌 */
        fun used() {
            if (screening != null) dislikes?.accept(screening, allowed)
        }
    }
}
