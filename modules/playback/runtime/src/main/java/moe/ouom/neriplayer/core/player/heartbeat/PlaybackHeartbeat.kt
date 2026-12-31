@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.heartbeat

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.STATE_PERSIST_DEBOUNCE_MS
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatBatchSelection
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatCandidateExhaustionTracker
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackCoordinator
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatQueuePlan
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository

private const val TAG = "NERI-Heartbeat"

/** 开启心动模式时一次往队列里补多少首。 */
internal const val HEARTBEAT_BATCH_SIZE = 30

/** 当前歌后面连续的心动歌少于等于这个数时，再补一批，免得播到头才去请求。 */
internal const val HEARTBEAT_REFILL_THRESHOLD = 3

internal class PlaybackHeartbeat(
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val queueEdits: PlayerQueueEditOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val backgroundIo: (suspend CoroutineScope.() -> Unit) -> Job,
    private val port: PlaybackHeartbeatPort
) {
    /** 本次心跳是否开启；进程内有效，跨进程恢复由持久化层负责。 */
    @Volatile
    private var heartbeatModeState: Int = HeartbeatMode.OFF

    /**
     * 心动模式开关的对外可观察状态，与 [PlayerManager.repeatModeFlow] 保持同构。
     *
     * UI 只能通过本 Flow 观察开关，不允许直接写 [heartbeatModeState]，
     * 以免出现「状态已变但界面未刷新」的分叉。
     */
    private val heartbeatModeStateFlow = MutableStateFlow(HeartbeatMode.OFF)

    /**
     * 「因进入一起听房间而被自动关闭」的次数，只增不减。
     *
     * 用计数器而不是布尔值：连续两次进房间各被关一次，UI 要各提示一次。
     * UI 只观察它的变化，不读具体数值。
     */
    private val heartbeatRoomAutoOffStateFlow = MutableStateFlow(0)

    /**
     * 「在房间里想开启却被拒绝」的次数，只增不减。
     *
     * 与 [heartbeatRoomAutoOffStateFlow] 分开，是因为两件事的提示文案不同：
     * 一个是「已关闭」，一个是「不能开启」。
     */
    private val heartbeatRoomRejectedStateFlow = MutableStateFlow(0)

    /** 由 `app` 的 DI 容器在启动时安装一次的官方仓库引用；未安装时官方能力视为不可用。 */
    @Volatile
    private var heartbeatOfficialRepository: NeteasePlaymodeIntelligenceRepository? = null

    /** 心跳选择器由 DI 容器注入；未注入时心动模式自动降级为「无操作」。 */
    @Volatile
    private var heartbeatSelectorHolder: HeartbeatNextTrackSelector? = null

    /**
     * 心动模式插进队列的歌（身份键）。
     *
     * 心动歌插在当前歌后面，原队列剩下的歌顺延；关闭心动时按这份记录把它们删掉，
     * 队列回到开启前的样子。随播放状态一起落盘，冷启动后关掉也能还原。
     */
    private val heartbeatInsertedKeys = LinkedHashSet<String>()

    /** 冷启动恢复后还没开始播放，此时不补歌，见 [applyHeartbeatMode]。名单正好在这时读出来 */
    @Volatile
    private var awaitingFirstPlay = false

    /** 同一时间只补一批，期间收到的请求合并为一次补货 */
    private val heartbeatFillLock = Any()
    private var heartbeatFillInFlight = false
    private var pendingHeartbeatFillReason: String? = null

    /**
     * 心动模式会话代次，每次开关状态变化就 +1。
     *
     * 光靠「当前歌」这个锚点挡不住一类过期结果：同一首歌上先关掉再打开时锚点没变，
     * 上一轮会话在途的请求回来后仍能通过锚点校验，被写进新一轮会话的待播槽。
     * 请求发起时记下代次，回来时代次变了就整份丢弃。
     */
    private val heartbeatSessionGeneration = AtomicInteger(0)

    /**
     * 候选耗尽判定：开着心动模式却连续 N 次拿不到候选时置位，
     * UI 据此提示「心动模式候选歌曲不足，已回退到原有模式」（任务书 §四）。
     */
    private val heartbeatCandidateExhaustion = HeartbeatCandidateExhaustionTracker()

    internal val isHeartbeatEnabled: Boolean
        get() = heartbeatModeState == HeartbeatMode.ON

    internal val heartbeatMode: Int
        get() = heartbeatModeState

    /**
     * 当前歌的身份键，用作预取结果的锚点。
     *
     * 预取是异步的，用户可能在结果回来前就切到别的歌；没有锚点的话，
     * 为 A 预取的候选会被当成 B 的下一首，进而截断 B 的队列尾部。
     */
    private fun heartbeatPendingAnchor(): String? =
        nowPlaying.currentSong.value?.let { HeartbeatSongIdentity.identityKey(it) }

    /** 心动模式只对网易云音源生效：外部音源（B 站 / YouTube）既不预取也不接管推进。 */
    internal fun isHeartbeatSourceSupported(): Boolean =
        nowPlaying.currentSong.value?.isNeteaseSource() == true

    fun installHeartbeatSelector(selector: HeartbeatNextTrackSelector) {
        heartbeatSelectorHolder = selector
    }

    fun installHeartbeatOfficialRepository(repository: NeteasePlaymodeIntelligenceRepository) {
        heartbeatOfficialRepository = repository
    }

    /**
     * 心动模式开关状态。UI 只读此 Flow；写只能经由 [PlayerManager.setHeartbeatMode]。
     */
    internal val heartbeatModeFlow: StateFlow<Int>
        get() = heartbeatModeStateFlow

    /**
     * 心动模式候选是否已耗尽。
     *
     * true 表示「开着心动模式但连续多次拿不到候选，已回退原有播放模式」，
     * UI 据此提示「心动模式候选歌曲不足，已回退到原有模式」（任务书 §四）。
     * 拿到一次候选即自动复位为 false，不需要手动清理。
     */
    internal val heartbeatCandidateExhaustedFlow: StateFlow<Boolean>
        get() = heartbeatCandidateExhaustion.isExhaustedFlow

    /**
     * 「进房间时心动模式被自动关掉」的计数，UI 观察它来弹一句提示。
     *
     * 一起听房间里的播放由房间控制，心动模式选出来的歌没人会听，
     * 所以加入房间时直接关掉（任务书 §八「优先房间控制」）。
     */
    internal val heartbeatRoomAutoOffFlow: StateFlow<Int>
        get() = heartbeatRoomAutoOffStateFlow

    /**
     * 「在房间里试图开启心动模式被拒绝」的计数，UI 观察它来弹一句提示。
     */
    internal val heartbeatRoomRejectedFlow: StateFlow<Int>
        get() = heartbeatRoomRejectedStateFlow


    /**
     * 开启或关闭心动模式。
     *
     * 开启时在当前歌后面一次补 [HEARTBEAT_BATCH_SIZE] 首心动歌，原队列顺延；
     * 关闭时复位选择器内部状态（失败计数/熔断），并把插进去的心动歌删掉，还原原队列。
     *
     * [userInitiated] 标记这次调用是不是用户点出来的。恢复上次会话的状态也会走本函数，
     * 那种情况不该被当成「用户刚开启」，否则冷启动会凭空弹提示。
     */
    internal fun setHeartbeatMode(
        mode: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        userInitiated: Boolean = commandSource == PlaybackCommandSource.LOCAL,
    ) = applyHeartbeatMode(mode, commandSource, userInitiated, restoring = false)

    /**
     * [restoring] 为 true 时是冷启动恢复：只恢复开关和插入记录，不落盘也不补歌。
     * 此时播放还没开始，落盘会把存档里「下次自动续播」的标记写成 false；
     * 补歌等开始播放、当前歌第一次变化时再做。
     */
    private fun applyHeartbeatMode(
        mode: Int,
        commandSource: PlaybackCommandSource,
        userInitiated: Boolean,
        restoring: Boolean,
    ) {
        val normalized = HeartbeatMode.normalized(mode)
        // 一起听房间里不允许开启：房间里的播放由房间控制，心动模式选出来的歌没人会听。
        // 只拦「开启」方向，关闭永远放行——否则用户进房间后就再也关不掉了。
        if (normalized == HeartbeatMode.ON && listenTogetherGate.isActive()) {
            heartbeatRoomRejectedStateFlow.value += 1
            NPLogger.d(TAG, "setHeartbeatMode: 一起听房间内不允许开启，已拒绝（source=$commandSource）")
            return
        }
        // 只有网易云官方推荐，没登录就没有歌可补；界面在未登录时不提供心动档，这里只是兜底
        if (normalized == HeartbeatMode.ON && !isHeartbeatOfficialLoggedIn()) {
            NPLogger.d(TAG, "setHeartbeatMode: 未登录网易云，不开启（source=$commandSource）")
            return
        }
        val changed = heartbeatModeState != normalized
        heartbeatModeState = normalized
        if (changed) {
            // 代次先 +1：上一轮会话在途的预取请求回来后会被判定为过期，不会串到新会话里
            heartbeatSessionGeneration.incrementAndGet()
            // 暂停状态下切开关不会有任何播放操作，不主动落盘就得等下一次播放才写，
            // 中途进程被杀会让重启后的开关回退到旧值。
            if (!restoring) port.scheduleStatePersist()
            NPLogger.d(TAG, "setHeartbeatMode: $normalized, source=$commandSource, restoring=$restoring")
            if (normalized == HeartbeatMode.OFF) {
                removeHeartbeatSongsFromQueue(
                    restoreQueue = !restoring && commandSource == PlaybackCommandSource.LOCAL
                )
                heartbeatCandidateExhaustion.reset()
                (heartbeatSelectorHolder as? HeartbeatNextTrackCoordinator)?.reset()
            } else {
                heartbeatCandidateExhaustion.reset()
                // 重新开启视为新会话：清空上一次会话的失败计数与熔断
                (heartbeatSelectorHolder as? HeartbeatNextTrackCoordinator)?.reset()
                // 用户重新开启是新会话；状态恢复要沿用落盘的记录，否则冷启动后关不回原队列
                if (userInitiated) synchronized(heartbeatInsertedKeys) { heartbeatInsertedKeys.clear() }
                if (!restoring) fillHeartbeatQueueAsync("enable")
            }
        }
        heartbeatModeStateFlow.value = normalized
    }

    private fun isHeartbeatOfficialLoggedIn(): Boolean {
        val repository = heartbeatOfficialRepository ?: return false
        return runCatching { repository.isLoggedIn() }.logFallback(TAG) { "查询网易云登录状态失败，按未登录处理" }.getOrDefault(false)
    }

    /**
     * 加入一起听房间时把心动模式关掉（任务书 §八「优先房间控制」）。
     *
     * 「直接关」而不是「先记住、退出房间再恢复」：用户离开房间后多半会换歌单继续听，
     * 自动恢复成心动模式反而会在不知情的情况下改变选歌行为，不如让他自己再开一次。
     *
     * 本来就没开就什么都不做，也不会弹提示——没发生的事不该打扰用户。
     */
    internal fun disableHeartbeatForListenTogetherRoom() {
        if (heartbeatModeState != HeartbeatMode.ON) return
        setHeartbeatMode(HeartbeatMode.OFF, PlaybackCommandSource.REMOTE_SYNC)
        heartbeatRoomAutoOffStateFlow.value += 1
        NPLogger.d(TAG, "disableHeartbeatForListenTogetherRoom: 进入一起听房间，心动模式已关闭")
    }

    /**
     * 恢复上次退出时的心动模式开关。
     *
     * 与用户手动切换走同一套状态重置，但不落盘、不补歌，见 [applyHeartbeatMode]。
     */
    internal fun restoreHeartbeatModeFromState(mode: Int, insertedKeys: List<String> = emptyList()) {
        synchronized(heartbeatInsertedKeys) {
            heartbeatInsertedKeys.clear()
            heartbeatInsertedKeys.addAll(insertedKeys)
        }
        awaitingFirstPlay = true
        applyHeartbeatMode(mode, PlaybackCommandSource.LOCAL, userInitiated = false, restoring = true)
    }

    /**
     * 随机与心动互斥：任何入口（平板迷你播放器、车机、歌单「随机播放」）开随机前都先关心动。
     * 必须在随机记下「还原队列」之前关：先关才能把插进来的心动歌删掉，还原队列才是原队列。
     */
    internal fun turnOffHeartbeatBeforeShuffle(enabled: Boolean, commandSource: PlaybackCommandSource) {
        if (!enabled || heartbeatModeState != HeartbeatMode.ON) return
        setHeartbeatMode(HeartbeatMode.OFF, commandSource)
    }

    /** 用户自己把这首歌加进队列（下一首播放 / 添加到末尾）后，它就不再算心动插入的，关心动时不能删。 */
    internal fun releaseHeartbeatOwnership(song: SongItem) {
        synchronized(heartbeatInsertedKeys) { heartbeatInsertedKeys.remove(heartbeatKeyOf(song)) }
    }

    /**
     * 整体替换队列（换歌单播放）前调用，此时队列还是旧的：此后队列里的歌都不归心动模式所有。
     *
     * 换成另一张歌单就关掉心动，与随机播放、私人漫游一致：否则新歌单第一首后面会插进一批推荐，
     * 听起来像又接回了原来的歌单。在同一张歌单里重新点歌不算换歌单，心动继续生效。
     */
    internal fun onQueueReplacing(songs: List<SongItem>, commandSource: PlaybackCommandSource) {
        val switchingPlaylist = heartbeatModeState == HeartbeatMode.ON && !isOriginalQueue(songs)
        // 先清空记录再关：旧队列马上整体换掉，不必先从里面逐首删心动歌
        synchronized(heartbeatInsertedKeys) { heartbeatInsertedKeys.clear() }
        if (switchingPlaylist) setHeartbeatMode(HeartbeatMode.OFF, commandSource, userInitiated = false)
    }

    /** 去掉心动插入的歌之后，当前队列是不是就是 [songs] 这张歌单 */
    private fun isOriginalQueue(songs: List<SongItem>): Boolean {
        val inserted = heartbeatInsertedSnapshot()
        val original = queueStore.snapshot().playlist.map(::heartbeatKeyOf).filterNot { it in inserted }
        return original == songs.map(::heartbeatKeyOf)
    }

    /** 落盘用：当前队列里由心动模式插入的歌。 */
    internal fun heartbeatInsertedKeysSnapshot(): List<String> =
        synchronized(heartbeatInsertedKeys) { heartbeatInsertedKeys.toList() }

    /** 当前歌变化后检查一次：后面的心动歌快播完了就再补一批。由 [PlayerManager.publishCurrentSong] 调用。 */
    internal fun heartbeatOnCurrentSongChanged(song: SongItem?) {
        if (song == null) return
        awaitingFirstPlay = false
        fillHeartbeatQueueAsync("songChanged")
    }

    /** 「不喜欢」多拦了歌，后面能放的可能不够了。等到换歌再补就晚了：后面没有别的歌时会直接停下 */
    internal fun heartbeatOnMoreBlocked() {
        if (!awaitingFirstPlay) fillHeartbeatQueueAsync("moreBlocked")
    }

    private fun heartbeatKeyOf(song: SongItem): String = HeartbeatSongIdentity.identityKey(song)

    private fun heartbeatInsertedSnapshot(): Set<String> =
        synchronized(heartbeatInsertedKeys) { heartbeatInsertedKeys.toSet() }

    private fun shouldFillHeartbeatQueue(): Boolean {
        if (heartbeatModeState != HeartbeatMode.ON) return false
        // 外部音源（B 站 / YouTube）没有网易云 id 可问；一起听房间的队列由房间控制
        if (!isHeartbeatSourceSupported() || listenTogetherGate.isActive()) return false
        // 开着心动时退出登录：不再请求，也就不会弹「拿不到推荐」
        if (!isHeartbeatOfficialLoggedIn()) return false
        val queue = queueStore.snapshot()
        if (queue.currentIndex !in queue.playlist.indices) return false
        val playable = HeartbeatQueuePlan.playableCount(
            queue.playlist, queue.currentIndex, heartbeatInsertedSnapshot(), queueSkipsIn(queue.playlist)
        )
        return playable <= HEARTBEAT_REFILL_THRESHOLD
    }

    /**
     * 在当前歌后面补一批心动歌。
     *
     * 选歌在后台线程，改队列回到主线程；期间开关被切过或用户切走了歌，结果整份丢弃。
     * 拿不到歌按原有顺序继续播。
     */
    internal fun fillHeartbeatQueueAsync(reason: String) {
        if (!shouldFillHeartbeatQueue()) return
        val selector = heartbeatSelectorHolder ?: return
        val currentSong = nowPlaying.currentSong.value ?: return
        synchronized(heartbeatFillLock) {
            if (heartbeatFillInFlight) {
                pendingHeartbeatFillReason = reason
                return
            }
            heartbeatFillInFlight = true
        }
        val anchor = heartbeatKeyOf(currentSong)
        val generation = heartbeatSessionGeneration.get()
        val queue = queueStore.snapshot().playlist.toList()
        val mainScope = runtimeSession.mainScope
        backgroundIo {
            val batch = selectHeartbeatBatch(selector, reason, currentSong, queue)
            val inserted = mainScope.async {
                applyHeartbeatBatch(reason, anchor, generation, batch)
            }.await() ?: return@backgroundIo
            recordHeartbeatBatch(selector, currentSong, inserted)
        }.invokeOnCompletion {
            // 确认完成前保持补货名额，防止下一批覆盖同一首歌的待确认结果
            val retry = synchronized(heartbeatFillLock) {
                heartbeatFillInFlight = false
                pendingHeartbeatFillReason.also { pendingHeartbeatFillReason = null }
            }
            if (retry != null) runtimeSession.mainScope.launch { fillHeartbeatQueueAsync(retry) }
        }
    }

    private suspend fun selectHeartbeatBatch(
        selector: HeartbeatNextTrackSelector,
        reason: String,
        seedSong: SongItem,
        queue: List<SongItem>,
    ): HeartbeatBatchSelection = try {
        selector.selectBatch(seedSong, queue, HEARTBEAT_BATCH_SIZE)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "补充心动歌失败（reason=$reason），按原队列继续", error)
        HeartbeatBatchSelection(emptyList())
    }

    private fun heartbeatBatchRetryReason(anchor: String, generation: Int): String? = when {
        heartbeatSessionGeneration.get() != generation || heartbeatModeState != HeartbeatMode.ON -> "sessionChanged"
        heartbeatPendingAnchor() != anchor -> "anchorMoved"
        else -> null
    }

    private fun applyHeartbeatBatch(
        reason: String,
        anchor: String,
        generation: Int,
        batch: HeartbeatBatchSelection,
    ): List<SongItem>? {
        val retry = heartbeatBatchRetryReason(anchor, generation)
        if (retry != null) {
            NPLogger.d(TAG, "补货期间会话或当前歌已变（reason=$reason, retry=$retry），丢弃")
            return null
        }
        // 请求期间进了一起听（含局域网）房间：队列由房间控制，结果不能插进去
        if (listenTogetherGate.isActive()) {
            NPLogger.d(TAG, "补货期间进入一起听房间（reason=$reason），丢弃")
            return null
        }
        if (batch.hasOfficialCandidates) {
            heartbeatCandidateExhaustion.onCandidate()
        } else {
            heartbeatCandidateExhaustion.onNoCandidate(anchor)
            NPLogger.d(TAG, "没有可补的心动歌（reason=$reason）")
        }
        return if (batch.songs.isEmpty()) emptyList() else insertHeartbeatBatch(batch.songs)
    }

    private suspend fun recordHeartbeatBatch(
        selector: HeartbeatNextTrackSelector,
        seedSong: SongItem,
        batch: List<SongItem>,
    ) = try {
        selector.onBatchAccepted(seedSong, batch)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "记录心动补货结果失败", error)
    }

    private fun insertHeartbeatBatch(batch: List<SongItem>): List<SongItem> {
        val inserted = heartbeatInsertedSnapshot()
        var added = emptyList<SongItem>()
        port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            val plan = HeartbeatQueuePlan.insertion(snapshot.playlist, snapshot.currentIndex, inserted, batch)
                ?: return@updateCurrentQueue null
            added = plan.songs
            PlayerQueueSnapshot.from(plan.playlist, snapshot.currentIndex)
        } ?: return emptyList()
        synchronized(heartbeatInsertedKeys) { added.forEach { heartbeatInsertedKeys.add(heartbeatKeyOf(it)) } }
        emitHeartbeatQueueUpdate()
        NPLogger.d(TAG, "补充心动歌 ${added.size} 首，queueSize=${queueStore.snapshot().playlist.size}")
        return added
    }

    /**
     * 关闭心动模式时删掉插进来的心动歌；正在播的那首保留，不打断播放，播完接回原队列。
     *
     * 一起听房间自动关闭时 [restoreQueue] 为 false：房间队列由房间同步，不能在本地改。
     */
    private fun removeHeartbeatSongsFromQueue(restoreQueue: Boolean) {
        val keys = synchronized(heartbeatInsertedKeys) {
            heartbeatInsertedKeys.toSet().also { heartbeatInsertedKeys.clear() }
        }
        if (!restoreQueue || keys.isEmpty()) return
        port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            queueEdits.remove(snapshot, HeartbeatQueuePlan.removalIndices(snapshot.playlist, snapshot.currentIndex, keys))
        } ?: return
        emitHeartbeatQueueUpdate()
        NPLogger.d(TAG, "关闭心动模式，已还原原队列，queueSize=${queueStore.snapshot().playlist.size}")
    }

    private fun emitHeartbeatQueueUpdate() {
        port.emitPlaybackCommand(
            type = "SET_QUEUE",
            source = PlaybackCommandSource.LOCAL,
            queue = queueStore.snapshot().playlist.toList(),
            currentIndex = queueStore.snapshot().currentIndex,
            positionMs = playbackStatus.positionMs.value,
        )
        port.scheduleStatePersist(debounceMs = 0L)
    }
}

internal interface PlaybackHeartbeatPort {
    fun scheduleStatePersist(debounceMs: Long = STATE_PERSIST_DEBOUNCE_MS)
    fun updateCurrentQueue(bumpDisplayRevision: Boolean, transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?): PlayerQueueSnapshot?
    fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>? = null, currentIndex: Int? = null, positionMs: Long? = null, shouldPlay: Boolean? = null)
}
