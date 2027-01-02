package moe.ouom.neriplayer.core.player.audio.focus

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.MixedPlaybackNotice

/**
 * 开着“允许与其他应用同时播放”时播放器不申请焦点。有一台华为手机重开应用后一直没有声音，关掉这个开关就没再出现（#1413），
 * 可能是系统不让没有焦点的应用出声，这一点还没有在手机上证实
 * 这里替播放器占住焦点，但不理会焦点变化，别的应用出声时音乐照常播放
 * 暂停后不交还，和播放器自己申请焦点时一致
 */
internal class MixedPlaybackFocusLease(
    private val port: SystemMixedPlaybackPort,
    private val audioManager: () -> AudioManager,
    private val onOtherAppSounds: () -> Unit
) {
    private val held = AtomicReference<Lease?>()

    /** 在主线程调用；申请排在播放器随后的指令前面，出声时已经占住焦点 */
    fun beforePlaybackStart() {
        if (!canHold()) return
        beforePlaybackStart(if (port.isPlaying()) port.playerSoundCount() else 0, port::runInPlayerOrder)
    }

    /** 一起听房间用的是另一个播放器，由它给出自己的声音数和指令顺序 */
    fun beforePlaybackStart(ownSounds: Int, inPlayerOrder: (() -> Unit) -> Unit) {
        if (canHold()) inPlayerOrder { if (canHold()) take(ownSounds) }
    }

    /** 关掉同时播放后马上交还，不然播放器或 USB 独占随后申请焦点时，会被当成别的应用开始播放 */
    fun releaseUnlessAllowed() {
        if (port.allowsMixedPlayback()) return
        release()
        MixedPlaybackNotice.dismiss()
    }

    fun release() {
        val lease = held.getAndSet(null) ?: return
        audioManager().abandonAudioFocusRequest(lease.request)
        NPLogger.i(TAG, "gave focus back")
    }

    private fun canHold(): Boolean = port.allowsMixedPlayback() && mayNeedFocusToBeHeard(Build.MANUFACTURER, Build.BRAND)

    private fun take(ownSounds: Int) {
        if (held.get() != null) return
        val manager = audioManager()
        // 此时申请会把正在出声的应用停掉，和允许同时播放的本意相反
        val others = manager.lastingSounds() - port.silentAnchorCount() - ownSounds
        if (others > 0) {
            NPLogger.i(TAG, "play without focus, other apps are playing, others=$others")
            return
        }
        val lease = Lease()
        if (!held.compareAndSet(null, lease)) return
        val granted = manager.requestAudioFocus(lease.request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) {
            held.compareAndSet(lease, null)
        } else if (held.get() !== lease) {
            // 申请途中主线程已经交还，那时系统里还没有这份申请
            manager.abandonAudioFocusRequest(lease.request)
        }
        NPLogger.i(TAG, "asked for focus, granted=$granted")
    }

    private fun AudioManager.lastingSounds(): Int =
        activePlaybackConfigurations.count { it.audioAttributes.usage !in SHORT_SOUNDS }

    private inner class Lease : AudioManager.OnAudioFocusChangeListener {
        // 声明自己处理压低，系统才不会在别的应用出声时直接压低或淡出音乐
        val request: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(this, Handler(Looper.getMainLooper()))
            .build()

        override fun onAudioFocusChange(change: Int) {
            // 交还之后才送到的通知已经过期
            if (held.get() !== this) return
            NPLogger.i(TAG, "focus change=$change")
            // 永久失去后系统不会再还回来，下次起播要重新申请
            if (change == AudioManager.AUDIOFOCUS_LOSS) held.compareAndSet(this, null)
            val otherAppStarted = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            // 来电也会暂时拿走焦点，那不是别的应用在播放
            if (otherAppStarted && audioManager().mode == AudioManager.MODE_NORMAL) onOtherAppSounds()
        }
    }

    private companion object {
        const val TAG = "NERI-MixedPlayback"
        /** 提示音很快就结束，也不会因为别人申请焦点而停下 */
        val SHORT_SOUNDS = setOf(
            AudioAttributes.USAGE_NOTIFICATION,
            AudioAttributes.USAGE_NOTIFICATION_EVENT,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
        )
    }
}

internal fun mayNeedFocusToBeHeard(manufacturer: String?, brand: String?): Boolean =
    listOf(manufacturer, brand).any { it.equals("huawei", ignoreCase = true) || it.equals("honor", ignoreCase = true) }
