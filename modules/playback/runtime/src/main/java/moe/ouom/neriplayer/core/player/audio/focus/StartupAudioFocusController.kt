package moe.ouom.neriplayer.core.player.audio.focus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController

object StartupAudioFocusController {
    private const val TAG = "NERI-StartupFocus"
    private val lock = Any()
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus = false
    private var usbExclusiveGuardEnabled = false
    private var requestedFocusGain = 0
    private var focusLeaseGeneration = 0L

    fun updateForUsbExclusivePlayback(
        context: Context,
        enabled: Boolean,
        reason: String
    ) {
        val hadGuard = synchronized(lock) { usbExclusiveGuardEnabled }
        if (enabled) {
            val focusGranted = request(
                context = context,
                reason = "usb_exclusive_guard:$reason",
                focusGain = AudioManager.AUDIOFOCUS_GAIN,
                usbExclusiveGuard = true
            )
            UsbExclusiveSessionController.setPlayerFocusSuppressed(
                suppressed = false,
                reason = "usb_exclusive_guard:$reason"
            )
            NPLogger.d(
                TAG,
                "USB exclusive holds media audio focus granted=$focusGranted reason=$reason " +
                    "package=${context.applicationContext.packageName}"
            )
        } else if (hadGuard) {
            releaseInternal("usb_exclusive_disabled:$reason", clearUsbGuard = true)
        }
    }

    fun updateForForeground(
        context: Context,
        enabled: Boolean,
        allowMixedPlayback: Boolean,
        usbExclusivePlayback: Boolean,
        usbExclusiveNativeActive: Boolean,
        transportActive: Boolean,
        reason: String
    ) {
        if (keepsLeaseForFocusReturn(reason)) return
        val shouldUseUsbExclusiveGuard = usbExclusivePlayback &&
            usbExclusiveNativeActive &&
            !allowMixedPlayback
        if (shouldUseUsbExclusiveGuard) {
            updateForUsbExclusivePlayback(
                context = context,
                enabled = true,
                reason = "$reason:native=$usbExclusiveNativeActive"
            )
            return
        }
        if (isUsbExclusiveGuardEnabled()) {
            updateForUsbExclusivePlayback(
                context = context,
                enabled = false,
                reason = reason
            )
        }
        if (enabled && !allowMixedPlayback && !transportActive) {
            if (!canPreemptAudioFocus(context)) {
                release("preempt_unavailable:$reason")
                return
            }
            request(
                context = context,
                reason = reason,
                focusGain = AudioManager.AUDIOFOCUS_GAIN,
                usbExclusiveGuard = false
            )
        } else {
            release("focus_not_owned:$reason:transport=$transportActive")
        }
    }

    fun release(reason: String) {
        releaseInternal(reason, clearUsbGuard = true)
    }

    /** 播放停下时归还焦点；因短暂失去焦点而暂停时留着申请，系统归还焦点后才能接着播放 */
    fun releaseUnlessAwaitingReturn(reason: String) {
        if (keepsLeaseForFocusReturn(reason)) return
        release(reason)
    }

    private fun keepsLeaseForFocusReturn(reason: String): Boolean {
        if (!isUsbExclusiveGuardEnabled()) return false
        if (!PlayerManager.playbackTransportOwner.isAwaitingUsbFocusReturn()) return false
        NPLogger.d(TAG, "keep USB exclusive focus request until focus returns reason=$reason")
        return true
    }

    fun forceRelease(reason: String) {
        release(reason)
    }

    fun acquireUsbExclusiveTransportFocus(
        context: Context,
        enabled: Boolean,
        reason: String
    ): Boolean {
        if (!enabled) return true
        val focusGranted = request(
            context = context,
            reason = "usb_exclusive_transport:$reason",
            focusGain = AudioManager.AUDIOFOCUS_GAIN,
            usbExclusiveGuard = true
        )
        if (!focusGranted) {
            UsbExclusiveSessionController.setPlayerFocusSuppressed(
                suppressed = false,
                reason = "usb_exclusive_transport_denied:$reason"
            )
            NPLogger.w(
                TAG,
                "USB exclusive transport continues without Android audio focus reason=$reason"
            )
        }
        return true
    }

    private fun canPreemptAudioFocus(context: Context): Boolean {
        return try {
            val manager = context.applicationContext
                .getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            !manager.isMusicActive && manager.activePlaybackConfigurations.isEmpty()
        } catch (error: Exception) {
            NPLogger.w(TAG, "Skipping preempt audio focus because playback state is unavailable", error)
            false
        }
    }

    private fun request(
        context: Context,
        reason: String,
        focusGain: Int,
        usbExclusiveGuard: Boolean
    ): Boolean {
        val matchingLeaseExists = synchronized(lock) {
            focusRequest != null &&
                hasFocus &&
                requestedFocusGain == focusGain &&
                usbExclusiveGuardEnabled == usbExclusiveGuard
        }
        if (matchingLeaseExists) return true
        releaseInternal("replace_focus:$reason", clearUsbGuard = false)
        val manager = context.applicationContext
            .getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val lease = synchronized(lock) {
            usbExclusiveGuardEnabled = usbExclusiveGuard
            requestedFocusGain = focusGain
            focusLeaseGeneration += 1L
            val generation = focusLeaseGeneration
            val request = buildFocusRequest(
                generation = generation,
                focusGain = focusGain,
                usbExclusiveGuard = usbExclusiveGuard
            )
            audioManager = manager
            focusRequest = request
            generation to request
        }
        val (generation, request) = lease
        val result = manager.requestAudioFocus(request)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val stillCurrent = synchronized(lock) {
            if (focusLeaseGeneration != generation || focusRequest !== request) {
                false
            } else {
                hasFocus = granted
                if (!granted) {
                    audioManager = null
                    focusRequest = null
                    requestedFocusGain = 0
                    usbExclusiveGuardEnabled = false
                }
                true
            }
        }
        if (!stillCurrent && granted) {
            runCatching { manager.abandonAudioFocusRequest(request) }
        }
        NPLogger.d(TAG, "request reason=$reason result=$result owned=${isFocused()}")
        return stillCurrent && granted
    }

    private fun releaseInternal(reason: String, clearUsbGuard: Boolean) {
        val lease = synchronized(lock) {
            if (clearUsbGuard) {
                usbExclusiveGuardEnabled = false
            }
            focusLeaseGeneration += 1L
            hasFocus = false
            requestedFocusGain = 0
            val manager = audioManager
            val request = focusRequest
            audioManager = null
            focusRequest = null
            if (manager != null && request != null) manager to request else null
        }
        UsbExclusiveSessionController.setPlayerFocusSuppressed(false, reason)
        val result = lease?.let { (manager, request) ->
            runCatching { manager.abandonAudioFocusRequest(request) }
                .onFailure { error ->
                    NPLogger.w(TAG, "release failed reason=$reason", error)
                }
                .getOrNull()
        }
        NPLogger.d(TAG, "release reason=$reason result=${result ?: "not_owned"}")
    }

    private fun buildFocusRequest(
        generation: Long,
        focusGain: Int,
        usbExclusiveGuard: Boolean
    ): AudioFocusRequest {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val listener = AudioManager.OnAudioFocusChangeListener listener@{ change ->
            val focusOwned = synchronized(lock) {
                if (focusLeaseGeneration != generation || focusRequest == null) {
                    return@listener
                }
                hasFocus = change == AudioManager.AUDIOFOCUS_GAIN
                hasFocus
            }
            if (usbExclusiveGuard) {
                val suppressPlayerPcm = shouldSuppressUsbExclusiveForFocusChange(change)
                handleUsbExclusiveFocusChange(change)
                UsbExclusiveSessionController.setPlayerFocusSuppressed(
                    suppressed = suppressPlayerPcm,
                    reason = "audio_focus_change:$change"
                )
            }
            NPLogger.d(TAG, "focus change=$change owned=$focusOwned generation=$generation")
        }
        return AudioFocusRequest.Builder(focusGain)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(!usbExclusiveGuard)
            .setOnAudioFocusChangeListener(
                listener,
                Handler(Looper.getMainLooper())
            )
            .build()
    }

    private fun handleUsbExclusiveFocusChange(change: Int) {
        when {
            change == AudioManager.AUDIOFOCUS_GAIN ->
                PlayerManager.playbackTransportOwner.resumeAfterUsbFocusReturn()
            shouldPauseUsbExclusiveForFocusChange(change) ->
                PlayerManager.pauseForUsbExclusiveFocusLoss(change)
            else -> PlayerManager.markUsbExclusiveFocusDisrupted(change)
        }
    }

    private fun isFocused(): Boolean = synchronized(lock) { hasFocus }

    internal fun holdsUsbExclusiveFocus(): Boolean = synchronized(lock) { usbExclusiveGuardEnabled && hasFocus }

    private fun isUsbExclusiveGuardEnabled(): Boolean = synchronized(lock) {
        usbExclusiveGuardEnabled
    }

}

internal fun shouldSuppressUsbExclusiveForFocusChange(change: Int): Boolean {
    return false
}

// 独占输出不经过系统混音，系统没法替它压低或停掉声音，不暂停就会和别的应用一起响
internal fun shouldPauseUsbExclusiveForFocusChange(change: Int): Boolean {
    return change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
}
