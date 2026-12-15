package moe.ouom.neriplayer.core.player.playback.volume

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.playback.fadeStepsFor
import kotlin.time.Duration.Companion.milliseconds

private const val TAG = "NERI-PlayerManager"

/** 音量状态需要的播放器能力；每次现读，播放器、作用域和播放状态都会在会话间替换 */
internal interface PlaybackVolumePort {
    val mainScope: CoroutineScope
    var playerVolume: Float
    fun isPlayerInitialized(): Boolean
    fun runPlayerActionOnMainThread(action: () -> Unit)
    fun currentSongName(): String?
    fun syncPlaybackControlPlayingState()
    fun isCastingActive(): Boolean
    fun isPendingMediaLoadActive(): Boolean
    fun isPlaying(): Boolean
    /** 挂起到播放器真正开始播放；在主线程的淡入任务里调用，随任务取消 */
    suspend fun awaitPlayerPlaying()
    fun isPlaybackActiveForRouteRestore(): Boolean
    fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean
    fun resetRuntimeWatchdog(reason: String)
    fun scheduleRuntimeWatchdog(reason: String)
}

internal fun shouldDeferAudioRouteMuteRestore(
    requiresExplicitRestore: Boolean
): Boolean = requiresExplicitRestore

internal fun resolveAudioRouteMuteRestoreVolume(
    currentVolume: Float,
    existingRestoreVolume: Float?
): Float? {
    return existingRestoreVolume?.takeIf { it > 0f }
        ?: currentVolume.coerceIn(0f, 1f).takeIf { it > 0f }
}

/**
 * 播放音量的临时状态：淡入任务、等淡出结束才执行的暂停，以及输出设备断开时的静音和待恢复音量。
 * 静音状态会被输出路由回调、服务和主线程跨线程读写，所以保持 @Volatile
 */
internal class PlaybackVolumeOwner(private val port: PlaybackVolumePort) {
    private var volumeFadeJob: Job? = null
    private var pendingPauseJob: Job? = null
        set(value) {
            field = value
            port.syncPlaybackControlPlayingState()
        }

    @Volatile
    var audioRouteMuteRestoreVolume: Float? = null
        private set

    @Volatile
    var audioRouteMuteRequiresExplicitRestore = false
        private set
    private val audioRouteMuteSuppressedState = MutableStateFlow(false)
    val audioRouteMuteSuppressedFlow: StateFlow<Boolean> = audioRouteMuteSuppressedState

    fun isPendingPauseActive(): Boolean = pendingPauseJob?.isActive == true

    fun isAudioRouteMuteSuppressed(): Boolean {
        return audioRouteMuteRestoreVolume?.let { it > 0f } == true
    }

    fun volumeWhileAudioRouteMuted(volume: Float): Float {
        return if (isAudioRouteMuteSuppressed()) 0f else volume
    }

    private fun isVolumeFadeActive(): Boolean = volumeFadeJob?.isActive == true

    fun cancelVolumeFade(resetToFull: Boolean = false) {
        val hadActiveFade = isVolumeFadeActive()
        if (hadActiveFade || resetToFull) {
            NPLogger.d(
                TAG,
                "cancelVolumeFade: hadActiveFade=$hadActiveFade, resetToFull=$resetToFull, currentSong=${port.currentSongName()}"
            )
        }
        volumeFadeJob?.cancel()
        volumeFadeJob = null
        if (resetToFull && !isAudioRouteMuteSuppressed() && port.isPlayerInitialized()) {
            port.runPlayerActionOnMainThread {
                runCatching { port.playerVolume = 1f }
            }
        }
    }

    fun startFadeIn(fadeDurationMs: Long) {
        if (isAudioRouteMuteSuppressed()) return
        val steps = fadeStepsFor(fadeDurationMs)
        if (steps <= 0) return
        val stepDelay = (fadeDurationMs / steps).coerceAtLeast(1L)
        volumeFadeJob = port.mainScope.launch {
            // 网络源从 play() 到出声可能要几百毫秒，按挂钟爬升会在静音中走完；只等这一次，缓冲恢复后不会重新淡入
            port.awaitPlayerPlaying()
            repeat(steps) { step ->
                delay(stepDelay.milliseconds)
                if (!port.isPlayerInitialized()) return@launch
                port.playerVolume = volumeWhileAudioRouteMuted(
                    ((step + 1).toFloat() / steps).coerceAtMost(1f)
                )
            }
            if (port.isPlayerInitialized()) {
                port.playerVolume = volumeWhileAudioRouteMuted(1f)
            }
            volumeFadeJob = null
        }
    }

    suspend fun fadeOutCurrentPlaybackIfNeeded(enabled: Boolean, fadeOutDurationMs: Long) {
        if (!enabled || !port.isPlayerInitialized()) {
            return
        }
        if (!port.isPlaying()) {
            return
        }
        val durationMs = fadeOutDurationMs.coerceAtLeast(0L)
        if (durationMs <= 0L) {
            return
        }

        cancelVolumeFade()
        val startVolume = withContext(Dispatchers.Main) { port.playerVolume.coerceIn(0f, 1f) }
        if (startVolume <= 0f) {
            return
        }
        NPLogger.d(
            TAG,
            "fadeOutCurrentPlaybackIfNeeded: durationMs=$durationMs, startVolume=$startVolume, currentSong=${port.currentSongName()}"
        )

        val steps = fadeStepsFor(durationMs)
        if (steps <= 0) return
        val stepDelay = (durationMs / steps).coerceAtLeast(1L)
        repeat(steps) { step ->
            val fraction = (step + 1).toFloat() / steps
            withContext(Dispatchers.Main) {
                if (!port.isPlayerInitialized()) {
                    return@withContext
                }
                port.playerVolume = volumeWhileAudioRouteMuted((startVolume * (1f - fraction)).coerceAtLeast(0f))
            }
            delay(stepDelay.milliseconds)
        }

        withContext(Dispatchers.Main) {
            if (port.isPlayerInitialized()) {
                port.playerVolume = 0f
            }
        }
        NPLogger.d(
            TAG,
            "fadeOutCurrentPlaybackIfNeeded completed: durationMs=$durationMs, currentSong=${port.currentSongName()}"
        )
    }

    /** 暂停要等淡出结束后才执行；任务结束时只清理仍指向自己的引用，新的暂停请求可能已经替换它 */
    fun schedulePauseAfterFadeOut(pause: suspend CoroutineScope.() -> Unit) {
        lateinit var scheduledPauseJob: Job
        scheduledPauseJob = port.mainScope.launch {
            try {
                pause()
            } finally {
                if (pendingPauseJob === scheduledPauseJob) {
                    pendingPauseJob = null
                }
            }
        }
        pendingPauseJob = scheduledPauseJob
    }

    /** 真正执行暂停时调用；此时可能正运行在暂停任务自身里，所以只解除引用不取消 */
    fun detachPendingPause() {
        pendingPauseJob = null
    }

    fun cancelPendingPauseRequest(resetVolumeToFull: Boolean = false) {
        val hadPendingPause = isPendingPauseActive()
        if (hadPendingPause || resetVolumeToFull) {
            NPLogger.d(
                TAG,
                "cancelPendingPauseRequest: hadPendingPause=$hadPendingPause, resetVolumeToFull=$resetVolumeToFull, currentSong=${port.currentSongName()}"
            )
        }
        pendingPauseJob?.cancel()
        pendingPauseJob = null
        if (resetVolumeToFull && hadPendingPause) {
            restoreFullVolumeAfterCancelledPause()
        }
    }

    private fun restoreFullVolumeAfterCancelledPause() {
        if (isAudioRouteMuteSuppressed() || !port.isPlayerInitialized()) return
        port.runPlayerActionOnMainThread {
            if (port.isPlayerInitialized()) {
                port.playerVolume = 1f
            }
        }
    }

    fun restoreFullVolumeUnlessMuted() {
        if (isAudioRouteMuteSuppressed()) return
        port.runPlayerActionOnMainThread {
            if (port.isPlayerInitialized()) port.playerVolume = 1f
        }
    }

    fun clearAudioRouteMuteSuppression(reason: String) {
        clearAudioRouteMuteSuppression(
            reason = reason,
            preserveExplicitRestore = port.shouldMuteListenTogetherListenerForAudioRouteLoss()
        )
    }

    fun clearAudioRouteMuteSuppression(
        reason: String,
        preserveExplicitRestore: Boolean
    ) {
        if (
            preserveExplicitRestore &&
            shouldDeferAudioRouteMuteRestore(audioRouteMuteRequiresExplicitRestore)
        ) {
            NPLogger.d(
                TAG,
                "clearAudioRouteMuteSuppression(): keep explicit listener mute, reason=$reason, currentSong=${port.currentSongName()}"
            )
            return
        }
        val suppressedVolume = audioRouteMuteRestoreVolume
        audioRouteMuteRestoreVolume = null
        audioRouteMuteRequiresExplicitRestore = false
        audioRouteMuteSuppressedState.value = false
        if (suppressedVolume == null) return
        port.resetRuntimeWatchdog(reason = "audio_route_mute_cleared")
        NPLogger.d(
            TAG,
            "clearAudioRouteMuteSuppression(): reason=$reason, suppressedVolume=$suppressedVolume, currentSong=${port.currentSongName()}"
        )
    }

    fun suppressPlaybackForAudioRouteLoss(reason: String) {
        if (!port.isPlayerInitialized() || port.isCastingActive()) return
        port.runPlayerActionOnMainThread {
            if (port.isPlayerInitialized()) muteForAudioRouteLoss(reason)
        }
    }

    private fun muteForAudioRouteLoss(reason: String) {
        val requiresExplicitRestore = port.shouldMuteListenTogetherListenerForAudioRouteLoss()
        val restoreVolume = captureAudioRouteMuteRestoreVolume()
        if (restoreVolume == null) {
            audioRouteMuteRestoreVolume = null
            audioRouteMuteRequiresExplicitRestore = false
            audioRouteMuteSuppressedState.value = false
            port.resetRuntimeWatchdog(reason = "audio_route_mute_noop")
            return
        }
        audioRouteMuteRestoreVolume = restoreVolume
        audioRouteMuteRequiresExplicitRestore =
            audioRouteMuteRequiresExplicitRestore || requiresExplicitRestore
        audioRouteMuteSuppressedState.value = true
        port.resetRuntimeWatchdog(reason = "audio_route_mute_entered")
        port.playerVolume = 0f
        NPLogger.d(
            TAG,
            "suppressPlaybackForAudioRouteLoss(): reason=$reason, capturedVolume=$restoreVolume, explicitRestore=${audioRouteMuteRequiresExplicitRestore}, currentSong=${port.currentSongName()}"
        )
    }

    /** 先取消淡入再读音量，读到的才是不会再变化的值；返回 null 表示本就无声且没有待恢复音量 */
    private fun captureAudioRouteMuteRestoreVolume(): Float? {
        val interruptedStart = isVolumeFadeActive() || port.isPendingMediaLoadActive()
        cancelVolumeFade(resetToFull = false)
        val currentVolume = runCatching { port.playerVolume.coerceIn(0f, 1f) }.getOrDefault(1f)
        return resolveAudioRouteMuteRestoreVolume(
            // 淡入被取消后不会再走向满音量，恢复时不能保留临时的零音量或中间值
            currentVolume = if (interruptedStart) 1f else currentVolume,
            existingRestoreVolume = audioRouteMuteRestoreVolume
        )
    }

    fun restoreAudioRouteMute() {
        val restoreVolume = audioRouteMuteRestoreVolume ?: run {
            audioRouteMuteRequiresExplicitRestore = false
            audioRouteMuteSuppressedState.value = false
            return
        }
        audioRouteMuteRestoreVolume = null
        audioRouteMuteRequiresExplicitRestore = false
        audioRouteMuteSuppressedState.value = false
        port.resetRuntimeWatchdog(reason = "audio_route_mute_restored")
        if (!port.isPlayerInitialized()) return
        port.runPlayerActionOnMainThread {
            if (!port.isPlayerInitialized()) return@runPlayerActionOnMainThread
            port.playerVolume = restoreVolume.coerceIn(0f, 1f)
            port.scheduleRuntimeWatchdog(reason = "audio_route_mute_restored")
            NPLogger.d(
                TAG,
                "restoreAudioRouteMuteImpl(): restoredVolume=$restoreVolume, currentSong=${port.currentSongName()}"
            )
        }
    }

    fun restorePlaybackAfterTransientAudioRouteLoss(reason: String) {
        if (shouldDeferAudioRouteMuteRestore(audioRouteMuteRequiresExplicitRestore)) {
            NPLogger.d(
                TAG,
                "restorePlaybackAfterTransientAudioRouteLoss(): keep listener muted until explicit restore, reason=$reason, currentSong=${port.currentSongName()}"
            )
            return
        }
        val restoreVolume = audioRouteMuteRestoreVolume ?: run {
            audioRouteMuteSuppressedState.value = false
            return
        }
        audioRouteMuteRestoreVolume = null
        audioRouteMuteSuppressedState.value = false
        port.resetRuntimeWatchdog(reason = "audio_route_mute_transient_restored")
        if (!port.isPlayerInitialized()) return
        if (!port.isPlaybackActiveForRouteRestore()) {
            NPLogger.d(
                TAG,
                "restorePlaybackAfterTransientAudioRouteLoss(): skipped restore for inactive playback, reason=$reason, currentSong=${port.currentSongName()}"
            )
            return
        }
        port.runPlayerActionOnMainThread {
            if (!port.isPlayerInitialized()) return@runPlayerActionOnMainThread
            port.playerVolume = restoreVolume.coerceIn(0f, 1f)
            port.scheduleRuntimeWatchdog(reason = "audio_route_mute_transient_restored")
            NPLogger.d(
                TAG,
                "restorePlaybackAfterTransientAudioRouteLoss(): reason=$reason, restoredVolume=$restoreVolume, currentSong=${port.currentSongName()}"
            )
        }
    }

    @get:VisibleForTesting
    @set:VisibleForTesting
    internal var volumeFadeJobForTest: Job?
        get() = volumeFadeJob
        set(value) {
            volumeFadeJob = value
        }

    @get:VisibleForTesting
    @set:VisibleForTesting
    internal var pendingPauseJobForTest: Job?
        get() = pendingPauseJob
        set(value) {
            pendingPauseJob = value
        }

    @VisibleForTesting
    internal fun overrideAudioRouteMuteForTest(
        restoreVolume: Float? = audioRouteMuteRestoreVolume,
        requiresExplicitRestore: Boolean = audioRouteMuteRequiresExplicitRestore,
        suppressed: Boolean = audioRouteMuteSuppressedState.value
    ) {
        audioRouteMuteRestoreVolume = restoreVolume
        audioRouteMuteRequiresExplicitRestore = requiresExplicitRestore
        audioRouteMuteSuppressedState.value = suppressed
    }
}
