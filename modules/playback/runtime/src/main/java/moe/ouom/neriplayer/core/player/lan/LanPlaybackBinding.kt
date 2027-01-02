package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.track.LanLocalIdentity
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lan.track.lanServerTrack
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.lanSharedCoverUrl
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MAX_LAN_DISPLAY_LENGTH = 512
private const val TAG = "LAN-Playback"

/** Player-owned command boundary. The LAN library receives values, never PlayerManager internals. */
internal object LanPlaybackBinding {
    private val playerHost: LanPlayerHost = PlayerManagerLanHostPort

    @Volatile var externalAudio: Boolean = false
    private val mutableActive = MutableStateFlow(false)
    val activeFlow = mutableActive.asStateFlow()
    var command: ((String, ListenTogetherTrack?, Double) -> Unit)? = null
        set(value) { field = value; mutableActive.value = value != null }
    var interruptAudio: ((String) -> Unit)? = null
    /** 房间播放器跟着“允许与其他应用同时播放”换焦点策略，不用退房重进 */
    var followFocusSetting: (() -> Unit)? = null
    var stopped: (() -> Unit)? = null
    var hostTrackEnded: ((ListenTogetherTrack?, Boolean) -> Unit)? = null
    var isHost: () -> Boolean = { false }
    val queueOffers = LanQueueOffers()
    @Volatile var guestPlayback: LanGuestPlaybackSnapshot? = null
    val active: Boolean get() = command != null
    val pendingQueueEdits: Boolean get() = LanPlayerQueueBinding.hasPendingMoves
    fun interrupt(reason: String = "AUDIO_SUSPENDED"): Boolean {
        if (!externalAudio) return false
        NPLogger.i(TAG, "interrupt room audio: reason=$reason")
        interruptAudio?.invoke(reason)
        return true
    }
    fun safetyPause(source: PlaybackCommandSource): Boolean =
        source == PlaybackCommandSource.LOCAL_SAFETY && interrupt()
    /** LAN 会话优先消费音频焦点丢失；否则回落到原音频路由处理。 */
    fun interruptOr(fallback: () -> Boolean): Boolean =
        interrupt() || fallback()
    /** 变速属房间级控制：LAN 会话中由主控统一下发，本机不单独改。 */
    fun blockSpeedChange(persist: Boolean): Boolean = persist && active
    /** 一起听监听端音频路由失效：优先中断 LAN 外部音频，无 LAN 会话时回落为静音抑制。 */
    fun routeLossInterruptOrSuppress(shouldMute: Boolean, reason: String) {
        if (!shouldMute) return
        if (interrupt()) return
        playerHost.suppressPlaybackForAudioRouteLoss(reason)
    }
    /** 服务销毁回调转发，保持 LanPlaybackBinding 与服务生命周期的单向依赖。 */
    fun notifyServiceStopped() { stopped?.invoke() }
    fun toggle(): Boolean = externalAudio && route("TOGGLE", PlaybackCommandSource.LOCAL)
    fun playExternal(song: SongItem, source: PlaybackCommandSource): Boolean {
        if (!externalAudio) return false
        if (LanPlayerQueueBinding.replaceCurrent(song, source)) return true
        route("NEXT", source, song, 0.0)
        return true
    }
    fun track(song: SongItem?): ListenTogetherTrack? = song?.let { item ->
        (lanServerTrack(item) ?: LanLocalIdentity.track(item)
            ?: with(PlayerListenTogetherSongMapper) { item.toListenTogetherTrackOrNull(includeLocal = false) })
            ?.let { track -> track.copy(streamUrl = null, streamUrls = emptyList(), mediaUri = null,
                name = track.name.lanDisplayText(), artist = track.artist.lanDisplayText(),
                album = track.album?.lanDisplayText(), durationMs = track.durationMs.coerceAtLeast(0),
                coverUrl = sequenceOf(track.coverUrl, item.coverUrl, item.originalCoverUrl)
                    .firstNotNullOfOrNull { lanSharedCoverUrl(track.copy(coverUrl = it)) }) }
    }
    fun route(intent: String, source: PlaybackCommandSource, song: SongItem? = playerHost.currentSongFlow.value, position: Double = playerHost.playbackPositionFlow.value / 1000.0): Boolean {
        if (source != PlaybackCommandSource.LOCAL) return false
        val callback = command ?: return false
        NPLogger.d(TAG, "local command handed to room: intent=$intent, id=${song?.id}, host=${isHost()}")
        if (intent == "NEXT") queueOffers.clear()
        callback(intent, track(song), position)
        return true
    }
    fun playlist(songs: List<SongItem>, index: Int, source: PlaybackCommandSource, fromCurrentQueue: Boolean = false): Boolean {
        if (!active || source != PlaybackCommandSource.LOCAL) return false
        if (LanPlayerQueueBinding.playlist(songs, index, source, fromCurrentQueue)) return true
        val selected = track(songs.getOrNull(index))
        NPLogger.d(TAG, "playlist handed to room: size=${songs.size}, index=$index, host=${isHost()}, trackResolved=${selected != null}")
        if (selected != null && isHost()) queueOffers.offer(songs, index, selected, fromCurrentQueue)
        command?.invoke("NEXT", selected, 0.0)
        return true
    }
    fun step(direction: Int, source: PlaybackCommandSource, force: Boolean = false): Boolean {
        if (!active || source != PlaybackCommandSource.LOCAL) return false
        if (LanPlayerQueueBinding.step(direction, force, source)) return true
        if (!isHost()) return route("STEP", source, position = direction.toDouble())
        val queue = playerHost.currentQueueFlow.value
        val index = if (direction > 0) PlayerQueueNavigationOwner.nextStep(queue.size, playerHost.currentIndex, playerHost.repeatModeSetting, force)?.index
            else PlayerQueueNavigationOwner.previousIndex(queue.size, playerHost.currentIndex, playerHost.repeatModeSetting)
        if (index != null && index in queue.indices) playlist(queue, index, source, fromCurrentQueue = true) else route("PAUSE", source)
        return true
    }
    fun ended(): Boolean {
        if (!active) return false
        if (isHost()) {
            val queue = playerHost.currentQueueFlow.value
            val lastInPlaylist = playerHost.currentIndex >= queue.lastIndex
            checkEndTimer(lastInPlaylist)
            val plan = queue.takeIf { it.isNotEmpty() }?.let {
                PlayerQueueNavigationOwner.listenTogetherFinishPlan(it.size, playerHost.currentIndex, playerHost.repeatModeSetting)
            }
            val index = plan?.takeIf { it.shouldAdvance }?.nextIndex
            val next = index?.let { nextIndex ->
                track(queue.getOrNull(nextIndex))?.also { queueOffers.offerNavigation(queue, nextIndex, it) }
            }
            NPLogger.d(TAG, "host track ended: nextIndex=$index, nextResolved=${next != null}, lastInPlaylist=$lastInPlaylist")
            hostTrackEnded?.invoke(next, lastInPlaylist)
        } else {
            // 整张列表的末尾仍由房主报告，避免成员先到曲末时提前触发定时器
            checkEndTimer(lastInPlaylist = false)
        }
        return true
    }

    fun checkEndTimer(lastInPlaylist: Boolean) {
        val timer = playerHost.trackEndSleepTimer()
        if (timer.shouldStopOnTrackEnd(lastInPlaylist)) {
            interrupt("SLEEP_TIMER")
            timer.cancel()
        }
    }

    fun onQueueCleared() {
        if (!active) return
        queueOffers.clear()
        if (isHost()) pauseRoomForEmptyQueue() else interrupt()
    }

    private fun pauseRoomForEmptyQueue(): Boolean = route("PAUSE", PlaybackCommandSource.LOCAL, null, 0.0)

    fun clear() { LanLocalIdentity.clear(); LanSharedPresentationStore.clear(); LanPlayerQueueBinding.clear(); externalAudio = false; interruptAudio = null; followFocusSetting = null; command = null; stopped = null; hostTrackEnded = null; isHost = { false }; queueOffers.clear(); guestPlayback = null }
}

private fun String.lanDisplayText(): String {
    if (length <= MAX_LAN_DISPLAY_LENGTH) return this
    val end = if (this[MAX_LAN_DISPLAY_LENGTH - 1].isHighSurrogate() && this[MAX_LAN_DISPLAY_LENGTH].isLowSurrogate())
        MAX_LAN_DISPLAY_LENGTH - 1 else MAX_LAN_DISPLAY_LENGTH
    return substring(0, end)
}
