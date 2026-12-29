package moe.ouom.neriplayer.core.player.playback.attempt

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.debug.PlayerMainThreadContract
import moe.ouom.neriplayer.core.player.policy.pending.shouldAcceptPlayerCallback
import moe.ouom.neriplayer.core.player.policy.pending.shouldExposePlayerCallbackState
import moe.ouom.neriplayer.core.player.runtime.stats.trackEndDeduplicationKey
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate

/** 测试保存和恢复全局单例时使用的完整快照 */
internal data class PlaybackAttemptSnapshot(
    val playJob: Job?,
    val requestToken: Long,
    val loadedMediaRequestToken: Long,
    val pendingMediaLoadActive: Boolean,
    val pendingMediaLoadPositionMs: Long,
    val candidates: List<PlaybackUrlCandidate>,
    val activeUrlIndex: Int,
    val resumePositionMs: Long,
    val commandSource: PlaybackCommandSource,
    val consecutivePlayFailures: Int,
    val positionGeneration: Long,
    val progressBaselinePositionMs: Long,
    val progressAdvanceReported: Boolean,
    val lastHandledTrackEndKey: String?,
    val lastTrackEndHandledAtMs: Long
)

/**
 * 当前这一次播放尝试的状态：请求令牌、在途解析任务、等待装载的媒体、候选地址、起播进度和曲目结束去重。
 * 请求令牌与缓存清理共用 [requestTokenLock]，清理在同一把锁里比对令牌，推进令牌不能绕开它
 */
internal class PlaybackAttemptOwner(
    private val requestTokenLock: Any,
    private val nowElapsedMs: () -> Long
) {
    var playJob: Job? = null
        private set

    @Volatile
    var requestToken = 0L
        private set

    @Volatile
    var loadedMediaRequestToken = 0L
        private set

    val pendingMediaLoad: StateFlow<Boolean>
        field = MutableStateFlow(false)

    @Volatile
    var pendingMediaLoadActive = false
        private set(value) {
            field = value
            pendingMediaLoad.value = value
        }

    @Volatile
    var pendingMediaLoadPositionMs = 0L
        private set

    var candidates: List<PlaybackUrlCandidate> = emptyList()
        private set
    var activeUrlIndex = 0
        private set
    var resumePositionMs = 0L
        private set
    var commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
        private set

    @Volatile
    var consecutivePlayFailures = 0
        private set

    var positionGeneration: Long = 0L
        private set

    var progressBaselinePositionMs = 0L
        private set
    var progressAdvanceReported = false
        private set

    var lastHandledTrackEndKey: String? = null
        private set
    var lastTrackEndHandledAtMs = 0L
        private set

    fun isPlayJobActive(): Boolean = playJob?.isActive == true

    fun attachPlayJob(job: Job) {
        playJob = job
    }

    fun cancelPlayJob() {
        playJob?.cancel()
        playJob = null
    }

    /** 起播前先停掉旧任务，句柄留到新任务挂上为止 */
    fun cancelPlayJobKeepingHandle() {
        playJob?.cancel()
    }

    /** 切歌令牌只应在主线程推进；自增与测试写入共用一把锁，即使有越界调用也不会丢失更新 */
    fun advanceRequestToken(): Long {
        PlayerMainThreadContract.check("advancePlaybackRequestToken")
        return synchronized(requestTokenLock) { ++requestToken }
    }

    fun isPendingMediaLoadActive(): Boolean = pendingMediaLoadActive

    fun beginMediaLoad(positionMs: Long) {
        pendingMediaLoadActive = true
        pendingMediaLoadPositionMs = positionMs
    }

    fun markMediaLoaded(requestToken: Long) {
        loadedMediaRequestToken = requestToken
        pendingMediaLoadActive = false
    }

    fun recordLoadedMediaRequest(requestToken: Long) {
        loadedMediaRequestToken = requestToken
    }

    fun finishPendingMediaLoad() {
        pendingMediaLoadActive = false
    }

    fun cancelPendingMediaLoad(retainedPositionMs: Long) {
        pendingMediaLoadActive = false
        pendingMediaLoadPositionMs = retainedPositionMs
    }

    fun updatePendingMediaLoadPosition(positionMs: Long) {
        pendingMediaLoadPositionMs = positionMs
    }

    fun acceptsPlayerCallback(): Boolean =
        shouldAcceptPlayerCallback(requestToken, loadedMediaRequestToken, isPendingMediaLoadActive())

    fun exposesPlayerCallbackState(): Boolean =
        shouldExposePlayerCallbackState(requestToken, loadedMediaRequestToken, isPendingMediaLoadActive())

    fun installCandidates(
        candidates: List<PlaybackUrlCandidate>,
        resumePositionMs: Long,
        commandSource: PlaybackCommandSource
    ) {
        this.candidates = candidates
        activeUrlIndex = 0
        this.resumePositionMs = resumePositionMs.coerceAtLeast(0L)
        this.commandSource = commandSource
    }

    fun clearCandidates() {
        candidates = emptyList()
        activeUrlIndex = 0
        resumePositionMs = 0L
        commandSource = PlaybackCommandSource.LOCAL
    }

    fun currentCandidate(): PlaybackUrlCandidate? = candidates.getOrNull(activeUrlIndex)

    fun selectCandidate(index: Int, resumePositionMs: Long) {
        activeUrlIndex = index
        this.resumePositionMs = resumePositionMs
    }

    fun recordPlayFailure() {
        consecutivePlayFailures++
    }

    fun resetPlayFailures() {
        consecutivePlayFailures = 0
    }

    fun advancePositionGeneration() {
        positionGeneration += 1L
    }

    fun resetProgressBaseline(positionMs: Long) {
        progressBaselinePositionMs = positionMs.coerceAtLeast(0L)
        progressAdvanceReported = false
    }

    /** 不能定位的媒体会从更早的位置播起，基线跟着实际位置走，否则播到请求的位置才算起播 */
    fun lowerProgressBaseline(positionMs: Long) {
        progressBaselinePositionMs = minOf(progressBaselinePositionMs, positionMs.coerceAtLeast(0L))
    }

    fun markProgressAdvanceReported() {
        progressAdvanceReported = true
    }

    fun resetTrackEndDeduplication() {
        lastHandledTrackEndKey = null
        lastTrackEndHandledAtMs = 0L
    }

    fun forgetHandledTrackEnd() {
        lastHandledTrackEndKey = null
    }

    fun recordTrackEndHandled(key: String, handledAtMs: Long) {
        lastHandledTrackEndKey = key
        lastTrackEndHandledAtMs = handledAtMs
    }

    fun markTrackEndHandledForStatsFallback(mediaId: String?, fallbackSongKey: String?) {
        lastHandledTrackEndKey = trackEndDeduplicationKey(
            mediaId = mediaId,
            fallbackSongKey = fallbackSongKey
        )
        lastTrackEndHandledAtMs = nowElapsedMs()
    }

    fun snapshotForTest(): PlaybackAttemptSnapshot = PlaybackAttemptSnapshot(
        playJob = playJob,
        requestToken = requestToken,
        loadedMediaRequestToken = loadedMediaRequestToken,
        pendingMediaLoadActive = pendingMediaLoadActive,
        pendingMediaLoadPositionMs = pendingMediaLoadPositionMs,
        candidates = candidates,
        activeUrlIndex = activeUrlIndex,
        resumePositionMs = resumePositionMs,
        commandSource = commandSource,
        consecutivePlayFailures = consecutivePlayFailures,
        positionGeneration = positionGeneration,
        progressBaselinePositionMs = progressBaselinePositionMs,
        progressAdvanceReported = progressAdvanceReported,
        lastHandledTrackEndKey = lastHandledTrackEndKey,
        lastTrackEndHandledAtMs = lastTrackEndHandledAtMs
    )

    /** 只写与当前值不同的字段，测试改一个字段时不会顺带覆盖后台协程刚写入的其他字段 */
    fun restoreForTest(snapshot: PlaybackAttemptSnapshot) {
        val current = snapshotForTest()
        restoreRequestStateForTest(snapshot, current)
        restoreCandidateStateForTest(snapshot, current)
        restoreProgressStateForTest(snapshot, current)
        restoreTrackEndStateForTest(snapshot, current)
    }

    private fun restoreRequestStateForTest(snapshot: PlaybackAttemptSnapshot, current: PlaybackAttemptSnapshot) {
        if (snapshot.playJob !== current.playJob) playJob = snapshot.playJob
        if (snapshot.requestToken != current.requestToken) {
            synchronized(requestTokenLock) { requestToken = snapshot.requestToken }
        }
        if (snapshot.loadedMediaRequestToken != current.loadedMediaRequestToken) {
            loadedMediaRequestToken = snapshot.loadedMediaRequestToken
        }
        if (snapshot.pendingMediaLoadActive != current.pendingMediaLoadActive) {
            pendingMediaLoadActive = snapshot.pendingMediaLoadActive
        }
        if (snapshot.pendingMediaLoadPositionMs != current.pendingMediaLoadPositionMs) {
            pendingMediaLoadPositionMs = snapshot.pendingMediaLoadPositionMs
        }
    }

    private fun restoreCandidateStateForTest(snapshot: PlaybackAttemptSnapshot, current: PlaybackAttemptSnapshot) {
        if (snapshot.candidates !== current.candidates) candidates = snapshot.candidates
        if (snapshot.activeUrlIndex != current.activeUrlIndex) activeUrlIndex = snapshot.activeUrlIndex
        if (snapshot.resumePositionMs != current.resumePositionMs) resumePositionMs = snapshot.resumePositionMs
        if (snapshot.commandSource != current.commandSource) commandSource = snapshot.commandSource
    }

    private fun restoreProgressStateForTest(snapshot: PlaybackAttemptSnapshot, current: PlaybackAttemptSnapshot) {
        if (snapshot.consecutivePlayFailures != current.consecutivePlayFailures) {
            consecutivePlayFailures = snapshot.consecutivePlayFailures
        }
        if (snapshot.positionGeneration != current.positionGeneration) positionGeneration = snapshot.positionGeneration
        if (snapshot.progressBaselinePositionMs != current.progressBaselinePositionMs) {
            progressBaselinePositionMs = snapshot.progressBaselinePositionMs
        }
        if (snapshot.progressAdvanceReported != current.progressAdvanceReported) {
            progressAdvanceReported = snapshot.progressAdvanceReported
        }
    }

    private fun restoreTrackEndStateForTest(snapshot: PlaybackAttemptSnapshot, current: PlaybackAttemptSnapshot) {
        if (snapshot.lastHandledTrackEndKey != current.lastHandledTrackEndKey) {
            lastHandledTrackEndKey = snapshot.lastHandledTrackEndKey
        }
        if (snapshot.lastTrackEndHandledAtMs != current.lastTrackEndHandledAtMs) {
            lastTrackEndHandledAtMs = snapshot.lastTrackEndHandledAtMs
        }
    }

    fun overrideForTest(transform: PlaybackAttemptSnapshot.() -> PlaybackAttemptSnapshot) {
        restoreForTest(snapshotForTest().transform())
    }
}
