package moe.ouom.neriplayer.core.player.dlna.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import java.util.concurrent.atomic.AtomicLong

internal class DlnaCastSession(
    private val _castStateFlow: MutableStateFlow<DlnaCastState> = MutableStateFlow(DlnaCastState())
) {
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val sessionStateLock = Any()
    val transportMutex = Mutex()

    val castStateFlow: StateFlow<DlnaCastState> = _castStateFlow
    val castState: DlnaCastState get() = _castStateFlow.value

    // Separate device-connection generation from per-track cast generation
    private val connectionGenerationCounter = AtomicLong(0L)
    private val trackGenerationCounter = AtomicLong(0L)
    val connectionGeneration: Long get() = connectionGenerationCounter.get()
    val trackGeneration: Long get() = trackGenerationCounter.get()

    @Volatile
    var desiredRemotePlaying = true
        private set
    @Volatile
    var pendingHandoffSnapshot: LocalHandoffSnapshot? = null
        private set
    @Volatile
    var rendererMediaConfirmed = false
        private set
    @Volatile
    var pendingConnectCastRequest: PendingCastRequest? = null
        private set
    @Volatile
    var userPausedOrStopped = false
        private set
    @Volatile
    var playerHost: PlayerSyncHost? = null
        private set

    fun updateCastState(transform: (DlnaCastState) -> DlnaCastState) = _castStateFlow.update(transform)

    fun nextConnectionGeneration(): Long = connectionGenerationCounter.incrementAndGet()

    fun nextTrackGeneration(): Long = trackGenerationCounter.incrementAndGet()

    fun isCurrentSessionAndTrack(expectedConnGen: Long, expectedTrackGen: Long, expectedUdn: String): Boolean =
        connectionGeneration == expectedConnGen &&
            trackGeneration == expectedTrackGen &&
            castState.activeDevice?.udn == expectedUdn

    fun isCastingActive(): Boolean = castState.isCastingActive

    fun updateDesiredRemotePlaying(playing: Boolean) {
        desiredRemotePlaying = playing
    }

    fun saveHandoffSnapshot(snapshot: LocalHandoffSnapshot?) {
        pendingHandoffSnapshot = snapshot
    }

    fun markRendererMediaConfirmed(confirmed: Boolean) {
        rendererMediaConfirmed = confirmed
    }

    fun deferConnectCast(request: PendingCastRequest?) {
        pendingConnectCastRequest = request
    }

    fun markUserPausedOrStopped(pausedOrStopped: Boolean) {
        userPausedOrStopped = pausedOrStopped
    }

    fun bindPlayerHost(host: PlayerSyncHost?) {
        playerHost = host
    }
}

internal class DlnaTransportProgress {
    @Volatile
    var currentTrackUriLoadedGen = -1L
        private set
    @Volatile
    var lastUserPauseAtMs = 0L
        private set
    @Volatile
    var hasStartedPlayingInGeneration = false
        private set
    @Volatile
    var consecutiveStoppedPolls = 0
        private set
    @Volatile
    var consecutiveEndPausedPolls = 0
        private set
    @Volatile
    var lastPlayingSampleMonoMs = 0L
        private set
    @Volatile
    var lastPlayingPositionMs = 0L
        private set
    // 最近一次 PLAYING 采样对应的 TrackURI，用来区分“同一首循环重播”和“已经切成下一首”
    @Volatile
    var lastPlayingTrackUri: String? = null
        private set
    // PLAYING 下连续观察到“曲尾回绕到片头”的次数；>0 时冻结 lastPlayingPositionMs 防止采样被片头值覆盖
    @Volatile
    var consecutivePlayingRewindPolls = 0
        private set
    @Volatile
    var playCommandConfirmedGen = -1L
        private set
    @Volatile
    var playCommandSentBootMs = 0L
        private set
    @Volatile
    var playCommandStartPosMs = 0L
        private set
    @Volatile
    var lastObservedTransportState = DlnaTransportState.UNKNOWN
        private set

    fun markTrackUriLoaded(generation: Long) {
        currentTrackUriLoadedGen = generation
    }

    fun recordUserPause(atMs: Long) {
        lastUserPauseAtMs = atMs
    }

    fun markStartedPlaying(started: Boolean) {
        hasStartedPlayingInGeneration = started
    }

    fun recordStoppedPoll(stopped: Boolean) {
        if (stopped) consecutiveStoppedPolls++ else consecutiveStoppedPolls = 0
    }

    fun resetStoppedPolls() {
        consecutiveStoppedPolls = 0
    }

    fun recordEndPausedPoll() {
        consecutiveEndPausedPolls++
    }

    fun resetEndPausedPolls() {
        consecutiveEndPausedPolls = 0
    }

    fun recordLastPlayingSample(positionMs: Long, sampleMonoMs: Long) {
        lastPlayingPositionMs = positionMs
        lastPlayingSampleMonoMs = sampleMonoMs
    }

    fun recordLastPlayingPosition(positionMs: Long) {
        lastPlayingPositionMs = positionMs
    }

    fun recordPlayingTrackUri(uri: String?) {
        lastPlayingTrackUri = uri
    }

    fun recordPlayingRewindPoll() {
        consecutivePlayingRewindPolls++
    }

    fun resetPlayingRewindPolls() {
        consecutivePlayingRewindPolls = 0
    }

    fun recordLastPlayingSampleTime(sampleMonoMs: Long) {
        lastPlayingSampleMonoMs = sampleMonoMs
    }

    fun clearLastPlayingSample() {
        lastPlayingPositionMs = 0L
        lastPlayingSampleMonoMs = 0L
        lastPlayingTrackUri = null
        consecutivePlayingRewindPolls = 0
    }

    fun confirmPlayCommandGeneration(generation: Long) {
        playCommandConfirmedGen = generation
    }

    fun recordPlayCommandTime(sentBootMs: Long) {
        playCommandSentBootMs = sentBootMs
    }

    fun recordPlayCommandStart(positionMs: Long) {
        playCommandStartPosMs = positionMs
    }

    fun clearPlayCommand() {
        playCommandConfirmedGen = -1L
        playCommandSentBootMs = 0L
        playCommandStartPosMs = 0L
    }

    fun observeTransportState(state: DlnaTransportState) {
        lastObservedTransportState = state
    }
}

internal class DlnaSeekState {
    private val seekSequenceCounter = AtomicLong(0L)
    val seekSequence: Long get() = seekSequenceCounter.get()

    @Volatile
    var pendingTrackSeekMs: Long? = null
        private set
    @Volatile
    var pendingTrackSeekGen = -1L
        private set
    @Volatile
    var latestRequestedSeekMs: Long? = null
        private set
    @Volatile
    var latestRequestedSeekGen = -1L
        private set
    @Volatile
    var pendingPausedSeekMs: Long? = null
        private set

    // 用户 seek 发出后，渲染器可能还在上报 seek 前的旧位置；
    // 这段时间内禁止把轮询采样当成“曲尾回绕到片头”，直到看到接近目标位置的采样或超时。
    @Volatile
    private var pendingSeekTargetMs: Long? = null
    @Volatile
    private var rewindSuppressionUntilMonoMs = 0L

    fun nextSeekSequence(): Long = seekSequenceCounter.incrementAndGet()

    fun markSeekRequested(targetMs: Long, nowMonoMs: Long) {
        pendingSeekTargetMs = targetMs
        rewindSuppressionUntilMonoMs = nowMonoMs + SEEK_REWIND_SUPPRESSION_MS
    }

    fun clearPendingSeek() {
        pendingSeekTargetMs = null
        rewindSuppressionUntilMonoMs = 0L
    }

    /** 超时自动解除抑制，避免 Seek 响应丢失/失败后永久压制曲末检测。 */
    fun isSeekInFlight(nowMonoMs: Long): Boolean {
        if (pendingSeekTargetMs == null) return false
        if (nowMonoMs >= rewindSuppressionUntilMonoMs) {
            pendingSeekTargetMs = null
            rewindSuppressionUntilMonoMs = 0L
            return false
        }
        return true
    }

    fun matchesPendingSeekTarget(observedPositionMs: Long): Boolean {
        val target = pendingSeekTargetMs ?: return false
        return kotlin.math.abs(observedPositionMs - target) <= SEEK_TARGET_TOLERANCE_MS
    }

    fun deferTrackSeek(positionMs: Long, generation: Long) {
        pendingTrackSeekMs = positionMs
        pendingTrackSeekGen = generation
    }

    /** 只读一次字段：判空后再用 !! 取值，中间可能被另一条线程清空 */
    fun pendingTrackSeekFor(generation: Long): Long? =
        pendingTrackSeekMs?.takeIf { pendingTrackSeekGen == generation }

    fun clearPendingTrackSeek() {
        pendingTrackSeekMs = null
        pendingTrackSeekGen = -1L
    }

    fun recordLatestRequest(positionMs: Long, generation: Long) {
        latestRequestedSeekMs = positionMs
        latestRequestedSeekGen = generation
    }

    fun clearLatestRequest() {
        latestRequestedSeekMs = null
        latestRequestedSeekGen = -1L
    }

    fun deferPausedSeek(positionMs: Long?) {
        pendingPausedSeekMs = positionMs
    }

    private companion object {
        const val SEEK_REWIND_SUPPRESSION_MS = 3_000L
        const val SEEK_TARGET_TOLERANCE_MS = 1_500L
    }
}
