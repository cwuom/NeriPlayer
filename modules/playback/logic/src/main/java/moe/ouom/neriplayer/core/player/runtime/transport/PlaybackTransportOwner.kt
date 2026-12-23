package moe.ouom.neriplayer.core.player.runtime.transport

import android.media.AudioManager
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.policy.command.shouldBootstrapPlaybackServiceOnAppLaunch
import moe.ouom.neriplayer.core.player.policy.command.shouldRunPlaybackServiceInForeground
import moe.ouom.neriplayer.core.player.policy.wake.DEFAULT_PLAYBACK_WAKE_MODE
import moe.ouom.neriplayer.core.player.policy.wake.resolveLoadingAwareWakeMode
import moe.ouom.neriplayer.core.player.policy.wake.resolvePlaybackWakeMode

data class PlaybackTransportSnapshot(
    val initialized: Boolean,
    val hasCurrentSong: Boolean,
    val resumeRequested: Boolean,
    val playJobActive: Boolean,
    val pendingPauseJobActive: Boolean,
    val playWhenReady: Boolean,
    val isPlaying: Boolean,
    val playerPlaybackState: Int,
    val currentPositionMs: Long,
    val restoredPlaybackCanAutoResume: Boolean,
    val playerInitialized: Boolean,
    val requestToken: Long
)

data class UsbFocusSnapshot(
    val enabled: Boolean,
    val mixedPlayback: Boolean,
    val effectiveNativePath: Boolean,
    val requestedNativePath: Boolean,
    val sinkPlaying: Boolean,
    val fallbackReason: String?,
    val nativeSource: String,
    val nativeOpened: Boolean,
    val nativeStreaming: Boolean,
    val nativeTransitioning: Boolean,
    val nativeTransportHealthy: Boolean,
    val openGateReason: String?
)

interface PlaybackTransportPort {
    fun ensureInitialized()
    fun transportSnapshot(includePosition: Boolean = false, includeRestore: Boolean = false): PlaybackTransportSnapshot
    fun usbFocusSnapshot(includeHealth: Boolean = false, includeOpenGate: Boolean = false): UsbFocusSnapshot
    fun isMainThread(): Boolean
    fun logFocusPolicy(usbEnabled: Boolean, mixedPlayback: Boolean, handleFocus: Boolean)
    fun setAudioAttributes(handleFocus: Boolean)
    fun updateForegroundFocusGuard(enabled: Boolean, usbEnabled: Boolean, mixedPlayback: Boolean,
                                   transportActive: Boolean)
    fun pauseForUsbFocusLoss(change: Int)
    fun resumeAfterUsbFocusReturn()
    fun setWakeMode(wakeMode: Int)
}

class PlaybackTransportOwner(
    private var mainScope: CoroutineScope,
    private val port: PlaybackTransportPort,
    private val nowElapsedMs: () -> Long
) {
    private var lastAutoTrackAdvanceAtMs = 0L
    @Volatile
    private var lastUsbFocusDisruptionAtMs = 0L
    /** 因短暂失去焦点而暂停时的请求令牌；用户按暂停、播放或切歌会推进令牌，记录随之失效 */
    @Volatile
    private var shortFocusLossToken: Long? = null
    @Volatile
    private var pausingForShortFocusLoss = false
    private var currentWakeMode = DEFAULT_PLAYBACK_WAKE_MODE
    private var mediaWakeMode = DEFAULT_PLAYBACK_WAKE_MODE
    private var mediaLoading = true

    fun rebindScope(mainScope: CoroutineScope) {
        this.mainScope = mainScope
    }

    fun resetForRelease() {
        lastAutoTrackAdvanceAtMs = 0L
        shortFocusLossToken = null
    }

    fun markAutoTrackAdvance() {
        lastAutoTrackAdvanceAtMs = nowElapsedMs()
    }

    fun isTransportActive(): Boolean {
        port.ensureInitialized()
        return isTransportActiveWithoutInitialization()
    }

    fun isTransportActiveWithoutInitialization(): Boolean =
        port.transportSnapshot().isActive()

    fun shouldRunForegroundService(): Boolean {
        port.ensureInitialized()
        val state = port.transportSnapshot()
        if (!state.initialized || !state.hasCurrentSong) return false
        return shouldRunPlaybackServiceInForeground(
            hasCurrentSong = state.hasCurrentSong,
            resumePlaybackRequested = state.resumeRequested,
            playJobActive = state.playJobActive,
            pendingPauseJobActive = state.pendingPauseJobActive,
            playWhenReady = state.playWhenReady,
            isPlaying = state.isPlaying,
            playerPlaybackState = state.playerPlaybackState
        )
    }

    fun shouldBootstrapService(): Boolean {
        port.ensureInitialized()
        val state = port.transportSnapshot(includeRestore = true)
        if (!state.initialized || !state.hasCurrentSong) return false
        return shouldBootstrapPlaybackServiceOnAppLaunch(
            hasCurrentSong = true,
            hasPendingRestoredPlaybackResume = state.restoredPlaybackCanAutoResume,
            resumePlaybackRequested = state.resumeRequested,
            playJobActive = state.playJobActive,
            pendingPauseJobActive = state.pendingPauseJobActive,
            playWhenReady = state.playWhenReady,
            isPlaying = state.isPlaying,
            playerPlaybackState = state.playerPlaybackState
        )
    }

    fun isBuffering(): Boolean {
        port.ensureInitialized()
        val state = port.transportSnapshot()
        if (!state.initialized || !state.isActive()) return false
        return state.hasBufferingIntent()
    }

    private fun PlaybackTransportSnapshot.hasBufferingIntent(): Boolean =
        playJobActive || playerPlaybackState == Player.STATE_BUFFERING

    fun shouldIgnoreExternalPause(source: String): Boolean {
        port.ensureInitialized()
        val state = port.transportSnapshot(includePosition = true)
        if (!state.initialized || !state.hasCurrentSong) return false
        if (source.isUserInitiatedExternalCommand()) return false
        if (shouldIgnoreUsbFocusPause(source, state)) return true
        return shouldGuardAutoTrackAdvancePause(state)
    }

    private fun shouldGuardAutoTrackAdvancePause(state: PlaybackTransportSnapshot): Boolean {
        if (!state.resumeRequested) return false
        val ageMs = nowElapsedMs() - lastAutoTrackAdvanceAtMs
        if (ageMs !in 0L..AUTO_TRANSITION_EXTERNAL_PAUSE_GUARD_MS) return false
        return state.isAutoAdvancePauseCandidate()
    }

    private fun PlaybackTransportSnapshot.isAutoAdvancePauseCandidate(): Boolean {
        if (playJobActive || playerPlaybackState == Player.STATE_ENDED) return true
        return playWhenReady && isAtStartOfReadyOrBufferingTrack()
    }

    private fun PlaybackTransportSnapshot.isAtStartOfReadyOrBufferingTrack(): Boolean {
        if (playerPlaybackState != Player.STATE_BUFFERING && playerPlaybackState != Player.STATE_READY) return false
        return currentPositionMs <= AUTO_TRANSITION_BUFFER_POSITION_GUARD_MS
    }

    fun markUsbFocusDisrupted(change: Int) {
        markUsbShortDisruption("audio_focus:$change")
    }

    fun markUsbShortDisruption(reason: String) {
        val usb = port.usbFocusSnapshot(includeOpenGate = true)
        if (!usb.enabled) return
        lastUsbFocusDisruptionAtMs = nowElapsedMs()
        val state = port.transportSnapshot()
        NPLogger.d(
            "NERI-PlayerManager",
            "USB exclusive short disruption noted: reason=$reason " +
                "enabled=${usb.enabled} allowMixed=${usb.mixedPlayback} " +
                "resumeRequested=${state.resumeRequested} playWhenReady=${state.playWhenReady} " +
                "isPlaying=${state.isPlaying} nativeSource=${usb.nativeSource} " +
                "nativeOpened=${usb.nativeOpened} nativeStreaming=${usb.nativeStreaming} " +
                "openGate=${usb.openGateReason ?: "open"}"
        )
    }

    fun isRecentUsbFocusDisruption(): Boolean {
        val usb = port.usbFocusSnapshot()
        if (!usb.isExclusive()) return false
        return isWithinUsbFocusPauseGuard()
    }

    private fun isWithinUsbFocusPauseGuard(): Boolean {
        val ageMs = nowElapsedMs() - lastUsbFocusDisruptionAtMs
        return ageMs in 0L..USB_EXCLUSIVE_FOCUS_PAUSE_GUARD_MS
    }

    fun pauseForUsbFocusLoss(change: Int) {
        val usb = port.usbFocusSnapshot()
        val state = port.transportSnapshot()
        if (!usb.isExclusive()) return
        if (!state.hasInitializedPlayer()) return
        if (!port.isMainThread()) {
            mainScope.launch { pauseForUsbFocusLoss(change) }
            return
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS) shortFocusLossToken = null
        if (!state.hasPlaybackIntent()) return
        NPLogger.w(
            "NERI-PlayerManager",
            "pause USB exclusive playback after audio focus loss: change=$change " +
                "playWhenReady=${state.playWhenReady} isPlaying=${state.isPlaying}"
        )
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pauseUntilUsbFocusReturns(change)
        else port.pauseForUsbFocusLoss(change)
    }

    // 播放线程可能在暂停返回前就来归还焦点，先立标记再暂停
    private fun pauseUntilUsbFocusReturns(change: Int) {
        pausingForShortFocusLoss = true
        try {
            port.pauseForUsbFocusLoss(change)
            shortFocusLossToken = port.transportSnapshot().requestToken
        } finally {
            pausingForShortFocusLoss = false
        }
    }

    /**
     * 播放因短暂失去焦点而停下，且用户之后没有按暂停、播放或切歌；这期间要保留焦点申请才能收到归还回调
     * 拖动进度只改变接着放的位置，不取消恢复，与系统输出一致
     */
    fun isAwaitingUsbFocusReturn(): Boolean {
        if (pausingForShortFocusLoss) return true
        val token = shortFocusLossToken ?: return false
        return port.transportSnapshot().isStillPausedAt(token) && port.usbFocusSnapshot().isExclusive()
    }

    private fun PlaybackTransportSnapshot.isStillPausedAt(token: Long): Boolean =
        requestToken == token && !hasPlaybackIntent()

    fun resumeAfterUsbFocusReturn() {
        if (!isAwaitingUsbFocusReturn()) return
        shortFocusLossToken = null
        NPLogger.i("NERI-PlayerManager", "resume USB exclusive playback after audio focus returned")
        port.resumeAfterUsbFocusReturn()
    }

    private fun UsbFocusSnapshot.isExclusive(): Boolean = enabled && !mixedPlayback

    private fun PlaybackTransportSnapshot.hasInitializedPlayer(): Boolean = initialized && playerInitialized

    private fun PlaybackTransportSnapshot.hasPlaybackIntent(): Boolean =
        resumeRequested || playWhenReady || isPlaying

    fun applyAudioFocusPolicy() {
        if (!port.transportSnapshot().playerInitialized) return
        if (port.isMainThread()) applyAudioFocusPolicyOnMainThread()
        else mainScope.launch { applyAudioFocusPolicyOnMainThread() }
    }

    fun applyAudioFocusPolicyOnMainThread() {
        if (!port.transportSnapshot().playerInitialized) return
        val usb = port.usbFocusSnapshot()
        val transportActive = isTransportActiveWithoutInitialization()
        val useGuard = usb.shouldGuardFocus(transportActive)
        val handleFocus = !usb.mixedPlayback && !usb.shouldBypassPlatformFocus()
        port.logFocusPolicy(usb.enabled, usb.mixedPlayback, handleFocus)
        port.setAudioAttributes(handleFocus)
        port.updateForegroundFocusGuard(
            enabled = useGuard,
            usbEnabled = usb.enabled,
            mixedPlayback = usb.mixedPlayback,
            transportActive = transportActive
        )
    }

    fun shouldUseUsbFocusGuard(): Boolean =
        port.usbFocusSnapshot().shouldGuardFocus(isTransportActiveWithoutInitialization())

    fun shouldBypassPlatformFocus(): Boolean = port.usbFocusSnapshot().shouldBypassPlatformFocus()

    fun isUsbNativePlaybackStable(): Boolean = port.usbFocusSnapshot(includeHealth = true).isStable()

    fun isUsbPlaybackActiveForForegroundService(): Boolean {
        val state = port.transportSnapshot()
        if (!state.playerInitialized || !state.isActive()) return false
        return port.usbFocusSnapshot().hasNativePlaybackActivity()
    }

    private fun UsbFocusSnapshot.hasNativePlaybackActivity(): Boolean {
        if (!enabled) return false
        return hasOpenNativeStream() || hasRequestedNativePath()
    }

    private fun UsbFocusSnapshot.hasOpenNativeStream(): Boolean = nativeStreaming || nativeOpened

    private fun UsbFocusSnapshot.hasRequestedNativePath(): Boolean =
        effectiveNativePath || requestedNativePath

    fun applyWakeModeForUrl(url: String?) {
        mediaWakeMode = resolvePlaybackWakeMode(url)
        mediaLoading = true
        updateWakeMode()
    }

    fun onMediaLoadingChanged(loading: Boolean) {
        mediaLoading = loading
        updateWakeMode()
    }

    fun applyInitialWakeMode() {
        mediaWakeMode = DEFAULT_PLAYBACK_WAKE_MODE
        mediaLoading = true
        port.setWakeMode(DEFAULT_PLAYBACK_WAKE_MODE)
        currentWakeMode = DEFAULT_PLAYBACK_WAKE_MODE
    }

    private fun updateWakeMode() {
        val mode = resolveLoadingAwareWakeMode(mediaWakeMode, mediaLoading)
        if (mode == currentWakeMode) return
        port.setWakeMode(mode)
        currentWakeMode = mode
    }

    private fun shouldIgnoreUsbFocusPause(source: String, state: PlaybackTransportSnapshot): Boolean {
        val usb = port.usbFocusSnapshot()
        if (!usb.isExclusive()) return false
        if (source.contains("stop", ignoreCase = true)) return false
        if (!state.hasPlaybackIntent()) return false
        return isRecentUsbFocusDisruption()
    }

    private fun PlaybackTransportSnapshot.isActive(): Boolean = initialized && hasCurrentSong &&
        hasTransportIntent()

    private fun PlaybackTransportSnapshot.hasTransportIntent(): Boolean =
        resumeRequested || playJobActive || pendingPauseJobActive || playWhenReady || isPlaying

    // 刚暂停时输出还没停稳，此时再申请会把焦点从别的应用手里抢回来
    private fun UsbFocusSnapshot.shouldGuardFocus(transportActive: Boolean): Boolean =
        transportActive && shouldUseFocusGuard()

    private fun UsbFocusSnapshot.shouldUseFocusGuard(): Boolean = enabled && !mixedPlayback &&
        effectiveNativePath && sinkPlaying && nativeSource == "player_pcm" && nativeStreaming

    private fun UsbFocusSnapshot.shouldBypassPlatformFocus(): Boolean {
        if (!enabled || mixedPlayback) return false
        if (nativePathRequiresFocusBypass()) return true
        val reason = fallbackReason ?: return true
        return reason.isTemporaryNativeFallback()
    }

    private fun UsbFocusSnapshot.nativePathRequiresFocusBypass(): Boolean =
        nativeTransitioning || hasOpenPlayerPcm() || effectiveNativePath

    private fun UsbFocusSnapshot.hasOpenPlayerPcm(): Boolean = nativeOpened && nativeSource == "player_pcm"

    private fun String.isTemporaryNativeFallback(): Boolean =
        TEMPORARY_FALLBACK_PREFIXES.any { startsWith(it) } ||
            TEMPORARY_FALLBACK_FRAGMENTS.any { contains(it, ignoreCase = true) }

    private fun UsbFocusSnapshot.isStable(): Boolean {
        if (!hasStableNativePath()) return false
        return nativeOpened && nativeStreaming && !nativeTransitioning && nativeTransportHealthy
    }

    private fun UsbFocusSnapshot.hasStableNativePath(): Boolean =
        enabled && !mixedPlayback && effectiveNativePath && sinkPlaying &&
            fallbackReason == null && nativeSource == "player_pcm"

    private fun String.isUserInitiatedExternalCommand(): Boolean =
        equals("intent_pause", ignoreCase = true) ||
            equals("intent_stop", ignoreCase = true) ||
            startsWith("media_session_", ignoreCase = true)

    private companion object {
        const val AUTO_TRANSITION_EXTERNAL_PAUSE_GUARD_MS = 2_000L
        const val AUTO_TRANSITION_BUFFER_POSITION_GUARD_MS = 1_500L
        const val USB_EXCLUSIVE_FOCUS_PAUSE_GUARD_MS = 3_000L
        val TEMPORARY_FALLBACK_PREFIXES = listOf("native_open_deferred", "native_reopen_cooling_down")
        val TEMPORARY_FALLBACK_FRAGMENTS = listOf("transport", "start", "play")
    }
}
