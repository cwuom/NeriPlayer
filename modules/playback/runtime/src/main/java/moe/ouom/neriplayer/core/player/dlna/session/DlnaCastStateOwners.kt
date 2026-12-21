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
    // 只记录渲染器真实上报的 PLAYING 采样，不受 seek 时乐观写入 target 的影响。
    // seek 失败回滚必须用这份值，否则连续 seek 时会把上一次未确认的 target 当成真实进度。
    @Volatile
    var lastObservedPlayingPositionMs = 0L
        private set
    @Volatile
    var lastObservedPlayingSampleMonoMs = 0L
        private set
    // 最近一次 PLAYING 采样对应的 TrackURI，用来区分“同一首循环重播”和“已经切成下一首”
    @Volatile
    var lastPlayingTrackUri: String? = null
        private set
    // PLAYING 下连续观察到“曲尾回绕到片头”的次数；>0 时冻结 lastPlayingPositionMs 防止采样被片头值覆盖
    @Volatile
    var consecutivePlayingRewindPolls = 0
        private set
    // 首次回绕采样落在片头窗口内的位置（-1 = 无候选）；后续确认采样允许在它基础上正常前进
    @Volatile
    var playingRewindCandidatePositionMs = -1L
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
    // 观测到“播完仍报 PLAYING 并从 00:00 重播同一 URI”的渲染器 UDN；后续曲目在曲尾前提前切歌
    @Volatile
    private var replaysAtEofUdn: String? = null

    fun markRendererReplayedAtEof(deviceUdn: String) {
        if (deviceUdn.isNotBlank()) replaysAtEofUdn = deviceUdn
    }

    fun rendererReplaysAtEof(deviceUdn: String): Boolean =
        deviceUdn.isNotBlank() && replaysAtEofUdn == deviceUdn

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

    /** 渲染器真实上报的 PLAYING 采样：同时更新回绕判定基线和失败回滚基线。 */
    fun recordLastPlayingSample(positionMs: Long, sampleMonoMs: Long) {
        lastPlayingPositionMs = positionMs
        lastPlayingSampleMonoMs = sampleMonoMs
        lastObservedPlayingPositionMs = positionMs
        lastObservedPlayingSampleMonoMs = sampleMonoMs
    }

    /**
     * 记录有效的 00:00 PLAYING 采样（例如成功 seek 到片头后）。
     * 只更新失败回滚用的真实采样基线，不覆盖曲尾回绕判定用的 lastPlayingPositionMs：
     * 自然播完回绕到片头的 0s 采样不能把冻结的曲尾基线冲掉。
     */
    fun recordObservedZeroPosition(nowMonoMs: Long) {
        lastObservedPlayingPositionMs = 0L
        lastObservedPlayingSampleMonoMs = nowMonoMs
    }

    /** seek 发出后乐观写入的目标位置：只影响回绕判定基线，不污染真实采样基线。 */
    fun recordOptimisticSeekTarget(positionMs: Long, nowMonoMs: Long) {
        lastPlayingPositionMs = positionMs
        lastPlayingSampleMonoMs = if (positionMs > 0L) nowMonoMs else 0L
    }

    /** seek 被拒绝：把基线恢复到最后一份真实采样并清空回绕候选。 */
    fun restoreObservedPlayingSample() {
        lastPlayingPositionMs = lastObservedPlayingPositionMs
        lastPlayingSampleMonoMs = lastObservedPlayingSampleMonoMs
        resetPlayingRewindPolls()
    }

    fun recordLastPlayingPosition(positionMs: Long) {
        lastPlayingPositionMs = positionMs
    }

    fun recordPlayingTrackUri(uri: String?) {
        lastPlayingTrackUri = uri
    }

    fun recordPlayingRewindPoll(candidatePositionMs: Long) {
        if (consecutivePlayingRewindPolls == 0) playingRewindCandidatePositionMs = candidatePositionMs
        consecutivePlayingRewindPolls++
    }

    fun resetPlayingRewindPolls() {
        consecutivePlayingRewindPolls = 0
        playingRewindCandidatePositionMs = -1L
    }

    fun recordLastPlayingSampleTime(sampleMonoMs: Long) {
        lastPlayingSampleMonoMs = sampleMonoMs
    }

    fun clearLastPlayingSample() {
        lastPlayingPositionMs = 0L
        lastPlayingSampleMonoMs = 0L
        lastObservedPlayingPositionMs = 0L
        lastObservedPlayingSampleMonoMs = 0L
        lastPlayingTrackUri = null
        consecutivePlayingRewindPolls = 0
        playingRewindCandidatePositionMs = -1L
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
    // 抑制窗口覆盖“SOAP 在途 + 生效后一段时间”：在途期间不能因 3s 窗口到期就提前解除
    // （SOAP callTimeout 达 8s），成功后再从成功时刻重新计时；另有硬超时兜底，避免响应丢失时永久压制。
    private val suppressionLock = Any()
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekSequence = -1L
    private var seekSoapInFlight = false
    private var rewindSuppressionUntilMonoMs = 0L
    private var seekHardDeadlineMonoMs = 0L

    fun nextSeekSequence(): Long = seekSequenceCounter.incrementAndGet()

    fun markSeekRequested(sequence: Long, targetMs: Long, nowMonoMs: Long) {
        synchronized(suppressionLock) {
            pendingSeekTargetMs = targetMs
            pendingSeekSequence = sequence
            seekSoapInFlight = true
            rewindSuppressionUntilMonoMs = nowMonoMs + SEEK_REWIND_SUPPRESSION_MS
            seekHardDeadlineMonoMs = nowMonoMs + SEEK_SOAP_IN_FLIGHT_TIMEOUT_MS
        }
    }

    /** SOAP Seek 成功返回：从成功时刻重新计算生效后的抑制窗口。 */
    fun markSeekSoapCompleted(sequence: Long, nowMonoMs: Long) {
        synchronized(suppressionLock) {
            if (pendingSeekTargetMs == null || pendingSeekSequence != sequence) return
            seekSoapInFlight = false
            rewindSuppressionUntilMonoMs = nowMonoMs + SEEK_REWIND_SUPPRESSION_MS
            seekHardDeadlineMonoMs = maxOf(
                seekHardDeadlineMonoMs,
                nowMonoMs + SEEK_REWIND_SUPPRESSION_MS + SEEK_HARD_TIMEOUT_GRACE_MS
            )
        }
    }

    fun clearPendingSeek() {
        synchronized(suppressionLock) {
            pendingSeekTargetMs = null
            pendingSeekSequence = -1L
            seekSoapInFlight = false
            rewindSuppressionUntilMonoMs = 0L
            seekHardDeadlineMonoMs = 0L
        }
    }

    /**
     * 是否仍处于 seek 抑制期。
     * - SOAP 在途：一直抑制到硬超时兜底（防止 3s 窗口先于 SOAP 生效而过期）；
     * - SOAP 已完成：从成功时刻起再保留 3s 生效窗口；
     * - 超过硬超时：自动解除，避免 Seek 响应丢失/失败后永久压制曲末检测。
     */
    fun isSeekInFlight(nowMonoMs: Long): Boolean {
        synchronized(suppressionLock) {
            if (pendingSeekTargetMs == null) return false
            if (nowMonoMs >= seekHardDeadlineMonoMs) {
                pendingSeekTargetMs = null
                pendingSeekSequence = -1L
                seekSoapInFlight = false
                rewindSuppressionUntilMonoMs = 0L
                seekHardDeadlineMonoMs = 0L
                return false
            }
            if (seekSoapInFlight) return true
            if (nowMonoMs >= rewindSuppressionUntilMonoMs) {
                pendingSeekTargetMs = null
                pendingSeekSequence = -1L
                rewindSuppressionUntilMonoMs = 0L
                seekHardDeadlineMonoMs = 0L
                return false
            }
            return true
        }
    }

    fun matchesPendingSeekTarget(observedPositionMs: Long): Boolean {
        synchronized(suppressionLock) {
            val target = pendingSeekTargetMs ?: return false
            return kotlin.math.abs(observedPositionMs - target) <= SEEK_TARGET_TOLERANCE_MS
        }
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
        // SOAP callTimeout 为 8000ms，在途硬超时留足余量
        const val SEEK_SOAP_IN_FLIGHT_TIMEOUT_MS = 15_000L
        const val SEEK_HARD_TIMEOUT_GRACE_MS = 2_000L
    }
}

/**
 * 所有 Seek 路径（直接 seek、暂停期间延期到 Play 成功后的 seek）共用的抑制/回滚记账。
 * 缺任一条路径都会在“曲尾 → 片头”的 seek 被拒绝/重试时留下未确认的曲尾基线，进而误切歌。
 */
internal class DlnaSeekGuard(
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState
) {
    /** 发出 Seek 前：重新 arm 抑制窗口、写入乐观目标、清空回绕候选。 */
    fun begin(targetMs: Long, nowMonoMs: Long, trackGeneration: Long): Long {
        val sequence = seek.nextSeekSequence()
        seek.markSeekRequested(sequence, targetMs, nowMonoMs)
        progress.recordOptimisticSeekTarget(targetMs, nowMonoMs)
        progress.resetPlayingRewindPolls()
        if (progress.playCommandConfirmedGen == trackGeneration) {
            progress.recordPlayCommandStart(targetMs)
            progress.recordPlayCommandTime(nowMonoMs)
        }
        return sequence
    }

    fun completed(sequence: Long, nowMonoMs: Long) {
        seek.markSeekSoapCompleted(sequence, nowMonoMs)
    }

    /** Seek 失败：只有序号仍属本次请求才回滚，避免覆盖更新的 seek。 */
    fun failed(sequence: Long) {
        if (seek.seekSequence != sequence) return
        progress.restoreObservedPlayingSample()
        seek.clearPendingSeek()
    }
}
