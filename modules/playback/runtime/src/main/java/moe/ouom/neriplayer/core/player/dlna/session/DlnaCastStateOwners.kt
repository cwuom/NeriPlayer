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
    // 最近一次 seek 发出前的可信位置（0 = 不知道）：seek 被拒绝时恢复，已接受但还没生效时用来认出旧位置
    @Volatile
    var positionBeforeSeekMs = 0L
        private set
    @Volatile
    private var sampleBeforeSeekMonoMs = 0L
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
    // 已确认“播完仍报 PLAYING 并从 00:00 重播同一 URI”的渲染器 UDN；只对它启用曲尾快轮询和提前切歌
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

    fun recordLastPlayingSample(positionMs: Long, sampleMonoMs: Long) {
        lastPlayingPositionMs = positionMs
        lastPlayingSampleMonoMs = if (positionMs > 0L) sampleMonoMs else 0L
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

    fun saveSampleBeforeSeek() {
        positionBeforeSeekMs = lastPlayingPositionMs
        sampleBeforeSeekMonoMs = lastPlayingSampleMonoMs
    }

    fun forgetSampleBeforeSeek() {
        positionBeforeSeekMs = 0L
        sampleBeforeSeekMonoMs = 0L
    }

    fun restoreSampleBeforeSeek() {
        recordLastPlayingSample(positionBeforeSeekMs, sampleBeforeSeekMonoMs)
        resetPlayingRewindPolls()
    }

    fun clearLastPlayingSample() {
        forgetSampleBeforeSeek()
        lastPlayingPositionMs = 0L
        lastPlayingSampleMonoMs = 0L
        lastPlayingTrackUri = null
        resetPlayingRewindPolls()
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

    /** SOAP Seek 成功返回：从成功时刻重新计算生效后的抑制窗口，返回仍在等待生效的目标位置。 */
    fun markSeekSoapCompleted(sequence: Long, nowMonoMs: Long): Long? {
        synchronized(suppressionLock) {
            val targetMs = pendingSeekTargetMs
            if (targetMs == null || pendingSeekSequence != sequence) return null
            seekSoapInFlight = false
            rewindSuppressionUntilMonoMs = nowMonoMs + SEEK_REWIND_SUPPRESSION_MS
            seekHardDeadlineMonoMs = maxOf(
                seekHardDeadlineMonoMs,
                nowMonoMs + SEEK_REWIND_SUPPRESSION_MS + SEEK_HARD_TIMEOUT_GRACE_MS
            )
            return targetMs
        }
    }

    /** 换歌时调用：上一首还在途的 seek 迟到返回后，不能记到新歌头上。 */
    fun retirePendingSeek() {
        nextSeekSequence()
        clearPendingSeek()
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

    /** Seek 已发出（或排队等装载），渲染器还没有答复 */
    fun isSeekUnanswered(): Boolean = synchronized(suppressionLock) { pendingSeekTargetMs != null && seekSoapInFlight }

    /** Seek 已被渲染器接受，正在等位置生效 */
    fun isSeekAccepted(): Boolean = synchronized(suppressionLock) { pendingSeekTargetMs != null && !seekSoapInFlight }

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
 * 所有 Seek 路径（直接 seek、装载期间排队的 seek、暂停期间延期到 Play 成功后的 seek）共用的记账。
 * 缺任一条路径都会在“曲尾 → 片头”的 seek 被拒绝/重试时留下未确认的曲尾基线，进而误切歌。
 * [stateLock] 与轮询采样共用，保证“检查序号 + 改写基线”不会和新的 seek 或采样交错。
 */
internal class DlnaSeekGuard(
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState,
    private val stateLock: Any
) {
    /** 发出 Seek 前：重新 arm 抑制窗口、写入乐观目标、清空回绕候选。 */
    fun begin(targetMs: Long, nowMonoMs: Long, trackGeneration: Long): Long = synchronized(stateLock) {
        // 上一个 seek 还没答复时，当前记录是它的目标而不是真实位置，保留更早存下的那份
        if (!seek.isSeekUnanswered()) progress.saveSampleBeforeSeek()
        val sequence = seek.nextSeekSequence()
        arm(sequence, targetMs, nowMonoMs)
        if (progress.playCommandConfirmedGen == trackGeneration) {
            progress.recordPlayCommandStart(targetMs)
            progress.recordPlayCommandTime(nowMonoMs)
        }
        sequence
    }

    /** 装载期间排队的 seek 真正发出时重新记账：准备音源可能要很久，请求时开的抑制窗口早已超时。 */
    fun resend(sequence: Long, targetMs: Long, nowMonoMs: Long) {
        synchronized(stateLock) {
            if (seek.seekSequence == sequence) arm(sequence, targetMs, nowMonoMs)
        }
    }

    private fun arm(sequence: Long, targetMs: Long, nowMonoMs: Long) {
        seek.markSeekRequested(sequence, targetMs, nowMonoMs)
        recordTarget(targetMs, nowMonoMs)
        progress.resetPlayingRewindPolls()
    }

    // 基线为 0 表示“不知道播到哪”，此时 STOPPED/00:00 会被当成播完；拖回片头是确定的位置，记成 1
    private fun recordTarget(targetMs: Long, nowMonoMs: Long) = progress.recordLastPlayingSample(targetMs.coerceAtLeast(1L), nowMonoMs)

    /** 从渲染器接受的时刻起算：装载期间排队的 seek 不能把准备音源的时间也算成已播放。 */
    fun completed(sequence: Long, nowMonoMs: Long) {
        synchronized(stateLock) {
            seek.markSeekSoapCompleted(sequence, nowMonoMs)?.let { recordTarget(it, nowMonoMs) }
            // 被取代的 seek 其实生效了，更早存下的位置随之作废
            if (seek.seekSequence != sequence) progress.forgetSampleBeforeSeek()
        }
    }

    /**
     * Seek 失败：目标位置从未生效，恢复到发出前的可信位置；否则紧接着在渲染器上按停止会因为没有基线被当成播完。
     * 序号已被更新的 seek 取代时不处理并返回 false。
     */
    fun failed(sequence: Long): Boolean = synchronized(stateLock) {
        if (seek.seekSequence != sequence) return false
        progress.restoreSampleBeforeSeek()
        // begin 把目标位置写成了推算起点，留着会让随后的暂停被推算成已到曲尾
        progress.recordPlayCommandStart(0L)
        progress.recordPlayCommandTime(0L)
        seek.clearPendingSeek()
        true
    }
}
