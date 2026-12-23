package moe.ouom.neriplayer.kmp.together

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.data.ltw.ListenTogetherSessionManager
import moe.ouom.neriplayer.data.ltw.mapping.ListenTogetherSongMapper
import moe.ouom.neriplayer.data.ltw.playback.ListenTogetherPlaybackHost
import moe.ouom.neriplayer.data.ltw.playback.authoritativeStreamUrlsForCurrentTrack
import moe.ouom.neriplayer.data.ltw.playback.currentStableKey
import moe.ouom.neriplayer.data.ltw.playback.shouldHoldListenTogetherPlaybackForSafetyPause
import moe.ouom.neriplayer.data.ltw.session.membership.resolveListenTogetherSessionRole
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AwaitsRoomStreamException
import moe.ouom.neriplayer.kmp.playback.LocalAction
import moe.ouom.neriplayer.kmp.playback.PlaybackRoom
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.PlayerState
import moe.ouom.neriplayer.kmp.playback.RepeatMode

/**
 * iOS 播放器和安卓那套一起听之间的转接。
 *
 * 播放器只在主线程改，房间的回调可能来自别的线程，改播放器前都先回到主线程；
 * 读状态则随时可以，读到的总是最新的
 */
internal class RoomPlayer(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val isMainThread: () -> Boolean,
    /** 按用户选的音质取一次线上地址，不用下载好的文件，也不找替代 */
    private val resolveOnline: suspend (Song) -> ResolvedStream,
    private val onRejected: (String) -> Unit
) : ListenTogetherPlaybackHost, PlaybackRoom {
    lateinit var session: ListenTogetherSessionManager
    lateinit var mapper: ListenTogetherSongMapper
    var onJoined: () -> Unit = {}

    private val songs = RoomSongs()
    private val commands = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var announcedShuffle = false

    // region 状态

    override val currentSongFlow: StateFlow<SongItem?> = derived { state -> state.song?.let(songs::item) }
    override val currentQueueFlow: StateFlow<List<SongItem>> = derived { songs.items(it.queue.songs) }
    override val isPlayingFlow: StateFlow<Boolean> = derived { it.status == PlaybackStatus.PLAYING }
    override val playWhenReadyFlow: StateFlow<Boolean> = derived { it.wantsToPlay && !it.awaitsRoomStream }
    override val playerPlaybackStateFlow: StateFlow<Int> = derived { state ->
        when (state.status) {
            PlaybackStatus.IDLE, PlaybackStatus.FAILED -> STATE_IDLE
            PlaybackStatus.LOADING -> if (state.awaitsRoomStream) STATE_IDLE else STATE_BUFFERING
            PlaybackStatus.BUFFERING -> STATE_BUFFERING
            PlaybackStatus.PLAYING, PlaybackStatus.PAUSED -> STATE_READY
        }
    }
    override val currentMediaUrlFlow: StateFlow<String?> = derived(::mediaUrl)
    override val repeatModeFlow: StateFlow<Int> = derived { it.queue.repeat.toMedia() }
    override val shuffleModeFlow: StateFlow<Boolean> = derived { it.queue.shuffled }
    override val playbackPositionFlow: StateFlow<Long> = derived { clock.now() }
    override val playbackCommandFlow: Flow<PlaybackCommand> = commands
    override val shuffleRestorePlaylistReference: List<SongItem>?
        get() {
            val queue = player.state.value.queue
            if (!queue.shuffled || queue.naturalOrder.isEmpty()) return null
            val byKey = queue.songs.associateBy { it.key }
            return queue.naturalOrder.mapNotNull(byKey::get).map(songs::item)
        }
    override val listenTogetherSyncPlaybackRate: Float get() = player.roomRate

    /** 已经下载好的歌没有网址，但也不需要房主的；给个占位，免得被当成放不了 */
    private fun mediaUrl(state: PlayerState): String? {
        val stream = state.stream ?: return null
        return if (stream.isLocalFile) LOCAL_FILE_URL else stream.roomUrl ?: state.song?.let { RoomStreams.decorate(it.platform, stream) }
    }

    private fun <T> derived(read: (PlayerState) -> T): StateFlow<T> = DerivedFlow(player.state, read)

    // endregion

    // region 进度

    /** 播放器的进度只能在主线程问，这里每隔一小会儿对一次表，中间按速度推算 */
    private class Clock(val positionMs: Long, val rate: Float, val at: TimeMark) {
        fun now(): Long = if (rate == 0f) positionMs else positionMs + (at.elapsedNow().inWholeMilliseconds * rate).toLong()
    }

    @Volatile
    private var clock = Clock(0, 0f, TimeSource.Monotonic.markNow())
    private var ticking: Job? = null

    private fun syncClock() {
        val state = player.current
        val rate = if (state.status == PlaybackStatus.PLAYING) state.rate * player.roomRate else 0f
        clock = Clock(player.positionMs(), rate, TimeSource.Monotonic.markNow())
    }

    // endregion

    // region 身份

    private val room: ListenTogetherRoomState? get() = session.roomState.value

    override val isActive: Boolean get() = !session.sessionState.value.roomId.isNullOrBlank()

    override val isController: Boolean
        get() = session.sessionState.value.let { resolveListenTogetherSessionRole(it.userUuid, it.role, room) } == CONTROLLER

    /** 进出房间、换房时调用 */
    fun onRoomChanged() {
        val active = isActive
        if (active && ticking == null) {
            announcedShuffle = player.current.queue.shuffled
            ticking = scope.launch {
                while (isActive) {
                    syncClock()
                    delay(CLOCK_EVERY_MS)
                }
            }
        }
        if (!active) {
            ticking?.cancel()
            ticking = null
            songs.forget()
            safety.value = Safety.NONE
        }
        player.onRoomChanged()
    }

    override fun onListenTogetherSessionJoined() = onMain(onJoined)

    // endregion

    // region 这台设备上的操作 → 房间

    override fun allows(song: Song?): Boolean {
        val reason = blockReason() ?: song?.takeUnless(RoomSongs::isShareable)?.let { "@local_playback_blocked" } ?: return true
        onRejected(reason)
        return false
    }

    override val acceptsControl: Boolean get() = blockReason() == null

    fun blockReason(): String? {
        val state = room ?: return null
        return when {
            isController -> null
            state.roomStatus == ListenTogetherRoomStatuses.CONTROLLER_OFFLINE -> R.message(R.string.listen_together_error_controller_offline)
            !state.settings.allowMemberControl -> R.message(R.string.listen_together_error_member_control_disabled)
            else -> null
        }
    }

    override fun onAction(action: LocalAction, state: PlayerState, positionMs: Long) {
        syncClock()
        val queue = state.queue
        val command = when (action) {
            LocalAction.PLAY, LocalAction.PAUSE, LocalAction.SEEK ->
                PlaybackCommand(type = action.name, source = PlaybackCommandSource.LOCAL, currentIndex = queue.index, positionMs = positionMs)
            LocalAction.MODE -> {
                val reordered = queue.shuffled != announcedShuffle
                announcedShuffle = queue.shuffled
                PlaybackCommand(
                    type = "PLAYBACK_MODE", source = PlaybackCommandSource.LOCAL,
                    queue = if (reordered) songs.items(queue.songs) else null, currentIndex = if (reordered) queue.index else null,
                    repeatMode = queue.repeat.toMedia(), shuffleEnabled = queue.shuffled
                )
            }
            else -> PlaybackCommand(
                type = QUEUE_COMMANDS.getValue(action), source = PlaybackCommandSource.LOCAL,
                queue = songs.items(queue.songs), currentIndex = queue.index, positionMs = positionMs
            )
        }
        commands.tryEmit(command)
    }

    override fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long) {
        clock = Clock(positionMs, 0f, TimeSource.Monotonic.markNow())
        commands.tryEmit(
            PlaybackCommand(
                type = "TRACK_FINISHED", source = PlaybackCommandSource.LOCAL,
                currentIndex = nextIndex, positionMs = positionMs, shouldPlay = continues
            )
        )
    }

    // endregion

    // region 房间 → 播放器

    override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String) =
        onMain { player.pauseForRoom() }

    override fun play(commandSource: PlaybackCommandSource) = onMain { player.resumeForRoom() }

    override fun seekTo(positionMs: Long, commandSource: PlaybackCommandSource) = onMain { player.seekForRoom(positionMs) }

    override fun playPlaylist(queue: List<SongItem>, currentIndex: Int, commandSource: PlaybackCommandSource) =
        onMain { player.playRoomQueue(songs.receive(queue), currentIndex) }

    override fun applyRemoteQueueUpdate(queue: List<SongItem>, currentIndex: Int) =
        onMain { player.placeRoomQueue(songs.receive(queue), currentIndex) }

    override fun applyListenTogetherPlaybackMode(repeatMode: Int?, shuffleEnabled: Boolean?) = onMain {
        player.setRoomMode(repeatMode?.toRepeat(), shuffleEnabled)
        announcedShuffle = player.current.queue.shuffled
    }

    override fun resetListenTogetherSyncPlaybackRate() = setListenTogetherSyncPlaybackRate(1f)

    override fun setListenTogetherSyncPlaybackRate(rate: Float) = onMain { player.setRoomRate(rate.coerceIn(0.95f, 1.05f)) }

    /** 换完马上更新进度，房间紧接着就会来读 */
    private fun onMain(action: () -> Unit) {
        if (isMainThread()) act(action) else scope.launch { act(action) }
    }

    private fun act(action: () -> Unit) {
        action()
        if (isActive) syncClock()
    }

    override fun isPendingMediaLoadActive(): Boolean = player.state.value.let { it.status == PlaybackStatus.LOADING && !it.awaitsRoomStream }

    override fun isTransportActive(): Boolean = player.state.value.let { it.wantsToPlay && !it.awaitsRoomStream }

    override fun isUsbExclusiveOutputEnabled(): Boolean = false

    // endregion

    // region 听众被来电之类打断

    /** WAITING：停着，等用户点播放；ASKING：正在问房间放到哪了 */
    private enum class Safety { NONE, WAITING, ASKING }

    private val safety = MutableStateFlow(Safety.NONE)

    override fun onSafetyPause() {
        safety.value = Safety.WAITING
    }

    override fun resumesFromSafetyPause(): Boolean {
        if (safety.value == Safety.NONE) return false
        if (isController) {
            safety.value = Safety.NONE
            return false
        }
        if (safety.compareAndSet(Safety.WAITING, Safety.ASKING)) session.resumeListenerAfterSafetyPause()
        return true
    }

    override fun retryListenTogetherSafetyPauseResume() {
        safety.compareAndSet(Safety.ASKING, Safety.WAITING)
    }

    override fun completeListenTogetherSafetyPauseResume() {
        safety.compareAndSet(Safety.ASKING, Safety.NONE)
    }

    override fun isListenTogetherSafetyPauseResumeInFlight(): Boolean = safety.value == Safety.ASKING

    override fun clearListenTogetherSafetyPause() {
        safety.value = Safety.NONE
    }

    override fun shouldHoldListenTogetherPlaybackForSafetyPause(causeType: String?): Boolean =
        shouldHoldListenTogetherPlaybackForSafetyPause(safety.value != Safety.NONE, causeType)

    // endregion

    // region 播放地址

    private val usesHostStreams: Boolean
        get() = isActive && !isController && room?.let { it.settings.shareAudioLinks && it.roomStatus == ListenTogetherRoomStatuses.ACTIVE } == true

    private fun isRoomTrack(song: SongItem): Boolean = usesHostStreams && room?.currentStableKey().let { it != null && it == stableKey(song) }

    override fun shouldWaitForListenTogetherAuthoritativeStream(song: SongItem): Boolean =
        isRoomTrack(song) && !isListenTogetherAuthoritativeStreamConfirmedUnavailable(song) && room?.authoritativeStreamUrlsForCurrentTrack().isNullOrEmpty()

    override fun isListenTogetherAuthoritativeStreamConfirmedUnavailable(song: SongItem): Boolean =
        isRoomTrack(song) && session.isControllerAudioLinkUnavailable(room?.roomId, stableKey(song))

    override fun isListenTogetherLocalResolutionPendingFor(song: SongItem): Boolean =
        isPendingMediaLoadActive() && currentSong()?.let(::stableKey) == stableKey(song)

    override fun currentPlaybackRequiresListenTogetherAuthoritativeStream(): Boolean =
        player.state.value.stream.let { it == null || it.isPreview }

    override fun currentListenTogetherShareableStreamUrls(): List<String> {
        if (isActive && !isController) return emptyList()
        val state = player.state.value
        return RoomStreams.shareable(state.song ?: return emptyList(), state.stream ?: return emptyList())
    }

    override fun currentSong(): SongItem? = currentSongFlow.value

    override fun stableKey(song: SongItem): String? = with(mapper) { song.toListenTogetherTrackOrNull()?.stableKey }

    override fun playbackPositionMs(): Long = playbackPositionFlow.value

    override fun playbackResolutionPending(): Boolean = isPendingMediaLoadActive()

    override suspend fun resolveShareableStreamUrls(song: SongItem): ListenTogetherStreamResolution {
        val target = RoomSongs.toSong(song)
        val stream = try {
            resolveOnline(target)
        } catch (_: NeriException) {
            return ListenTogetherStreamResolution(emptyList(), false)
        }
        return ListenTogetherStreamResolution(RoomStreams.shareable(target, stream), stream.isPreview)
    }

    override fun hasUsableLocalDirectStream(track: ListenTogetherTrack): Boolean {
        val state = player.state.value
        val stream = state.stream ?: return false
        return !stream.isPreview && state.song?.let(songs::item)?.let(::stableKey) == track.stableKey
    }

    /**
     * 听众先用自己的来源；自己放不了或只有试听时用房主分享的地址，还没到就先等着。
     * 房主也给不出来时，才轮到找替代、放试听
     */
    suspend fun resolve(song: Song, own: suspend (allowsReplacement: Boolean) -> ResolvedStream): ResolvedStream {
        val item = songs.item(song)
        if (!isRoomTrack(item)) return own(true)
        val mine = try {
            Result.success(own(false))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
        mine.getOrNull()?.takeUnless { it.isPreview }?.let { return it }
        room?.authoritativeStreamUrlsForCurrentTrack()?.let { RoomStreams.fromHost(song, it) }?.let { return it }
        if (shouldWaitForListenTogetherAuthoritativeStream(item)) throw AwaitsRoomStreamException()
        return own(true)
    }

    // endregion

    private companion object {
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val CLOCK_EVERY_MS = 500L
        const val CONTROLLER = "controller"
        const val LOCAL_FILE_URL = "https://localhost/downloaded"
        val QUEUE_COMMANDS = mapOf(
            LocalAction.PLAY_LIST to "PLAY_PLAYLIST", LocalAction.JUMP to "PLAY_FROM_QUEUE", LocalAction.NEXT to "NEXT",
            LocalAction.PREVIOUS to "PREVIOUS", LocalAction.QUEUE to "SET_QUEUE"
        )

        fun RepeatMode.toMedia(): Int = when (this) {
            RepeatMode.OFF -> 0
            RepeatMode.ONE -> 1
            RepeatMode.ALL -> 2
        }

        fun Int.toRepeat(): RepeatMode? = when (this) {
            0 -> RepeatMode.OFF
            1 -> RepeatMode.ONE
            2 -> RepeatMode.ALL
            else -> null
        }
    }
}

/** 随时能读到最新值的派生状态：直接读源头，不必等收集协程轮到它 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class DerivedFlow<S, T>(private val source: StateFlow<S>, private val read: (S) -> T) : StateFlow<T> {
    override val value: T get() = read(source.value)
    override val replayCache: List<T> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        source.map { read(it) }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
