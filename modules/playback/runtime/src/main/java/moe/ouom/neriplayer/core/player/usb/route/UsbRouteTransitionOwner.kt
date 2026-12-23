package moe.ouom.neriplayer.core.player.usb.route

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.time.Duration.Companion.milliseconds

internal class UsbRouteTransitionOwner(
    private val scope: CoroutineScope,
    private val onToggleTimeout: (String) -> Unit,
    initialGeneration: Long = 0L,
    initialRecoveryAttempts: Int = 0
) {
    @Volatile
    var generation = initialGeneration
        private set

    @Volatile
    var systemAudioReleaseInProgress = false
        private set

    @Volatile
    var toggleActive = false
        private set

    @Volatile
    var toggleReason = ""
        private set

    /** 关闭独占后要接着播；只属于当前这次关闭，超时、取消或释放结束就作废 */
    @Volatile
    var resumeAfterDisable = false
        private set

    var recoveryAttempts = initialRecoveryAttempts
        private set

    private var systemAudioReleaseJob: Job? = null
    private var systemAudioWatchdogJob: Job? = null
    private var toggleJob: Job? = null
    private var openGatePlaybackJob: Job? = null

    fun advanceGeneration(): Long = ++generation

    fun resetRecoveryAttempts() {
        recoveryAttempts = 0
    }

    fun claimRecoveryAttempt(maxAttempts: Int): Int? {
        if (recoveryAttempts >= maxAttempts) return null
        recoveryAttempts += 1
        return recoveryAttempts
    }

    fun beginUiToggle(targetEnabled: Boolean, resumePlayback: Boolean = false): Boolean {
        if (toggleActive) return false
        toggleActive = true
        resumeAfterDisable = resumePlayback
        toggleReason = if (targetEnabled) "usb_exclusive_enabled" else "usb_exclusive_disabled"
        scheduleToggleTimeout(
            toggleReason,
            "unlock stale USB toggle transition before settings flow update",
            "usb_toggle_ui_timeout:$toggleReason"
        )
        return true
    }

    /** 独占已经在关闭时，把“接着播”并入这次关闭；没有进行中的关闭则返回 false */
    fun joinDisableWithResume(): Boolean {
        val disabling = systemAudioReleaseInProgress || toggleActive && toggleReason == "usb_exclusive_disabled"
        if (!disabling) return false
        resumeAfterDisable = true
        if (!toggleActive) beginSettingToggle(hasMediaToReconfigure = true, enabled = false)
        return true
    }

    fun takeResumeAfterDisable(): Boolean {
        val requested = resumeAfterDisable
        resumeAfterDisable = false
        return requested
    }

    fun cancelResumeAfterDisable() {
        resumeAfterDisable = false
    }

    fun beginSettingToggle(hasMediaToReconfigure: Boolean, enabled: Boolean) {
        toggleActive = hasMediaToReconfigure
        toggleReason = if (hasMediaToReconfigure) {
            if (enabled) "usb_exclusive_enabled" else "usb_exclusive_disabled"
        } else {
            ""
        }
        toggleJob?.cancel()
        toggleJob = null
        if (hasMediaToReconfigure) {
            scheduleToggleTimeout(
                toggleReason,
                "forcing USB toggle transition unlock after timeout",
                "usb_toggle_timeout"
            )
        }
    }

    private fun scheduleToggleTimeout(reason: String, logMessage: String, preparingReason: String) {
        toggleJob?.cancel()
        toggleJob = scope.launch {
            delay(TOGGLE_TIMEOUT_MS.milliseconds)
            if (!toggleActive || toggleReason != reason) return@launch
            NPLogger.w("NERI-UsbExclusive", "$logMessage: reason=$reason")
            clearToggle()
            onToggleTimeout(preparingReason)
        }
    }

    fun clearToggle() {
        toggleActive = false
        toggleReason = ""
        resumeAfterDisable = false
        toggleJob?.cancel()
        toggleJob = null
    }

    fun beginSystemAudioRelease() {
        systemAudioReleaseJob?.cancel()
        systemAudioReleaseJob = null
        systemAudioReleaseInProgress = true
    }

    fun finishSystemAudioRelease() {
        systemAudioReleaseInProgress = false
        cancelResumeAfterDisable()
    }

    fun launchSystemAudioRelease(block: suspend () -> Unit) {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (systemAudioReleaseJob === job) {
                    systemAudioReleaseJob = null
                    finishSystemAudioRelease()
                }
            }
        }
        systemAudioReleaseJob = job
        job.start()
    }

    fun launchUntrackedRelease(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    fun cancelSystemAudioRelease(reason: String) {
        cancelSystemAudioWatchdog()
        val job = systemAudioReleaseJob
        if (job?.isActive == true) {
            NPLogger.i("NERI-UsbExclusive", "cancel stale Android audio release before USB activation: reason=$reason")
            job.cancel()
        }
        systemAudioReleaseJob = null
        finishSystemAudioRelease()
    }

    fun hasActiveSystemAudioRelease(): Boolean = systemAudioReleaseJob?.isActive == true

    fun cancelSystemAudioWatchdog() {
        systemAudioWatchdogJob?.cancel()
        systemAudioWatchdogJob = null
    }

    fun launchSystemAudioWatchdog(delayMs: Long, block: suspend () -> Unit) {
        cancelSystemAudioWatchdog()
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs.milliseconds)
            if (systemAudioWatchdogJob !== job) return@launch
            systemAudioWatchdogJob = null
            block()
        }
        systemAudioWatchdogJob = job
        job.start()
    }

    fun cancelOpenGatePlayback() {
        openGatePlaybackJob?.cancel()
        openGatePlaybackJob = null
    }

    fun launchOpenGatePlayback(block: suspend () -> Unit) {
        cancelOpenGatePlayback()
        openGatePlaybackJob = scope.launch { block() }
    }

    fun cancelRouteJobs() {
        systemAudioReleaseJob?.cancel()
        systemAudioReleaseJob = null
        cancelSystemAudioWatchdog()
        toggleJob?.cancel()
        toggleJob = null
        cancelOpenGatePlayback()
        finishSystemAudioRelease()
        toggleActive = false
        toggleReason = ""
    }

    private companion object {
        const val TOGGLE_TIMEOUT_MS = 8_000L
    }
}
