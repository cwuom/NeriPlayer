package moe.ouom.neriplayer.core.player.audio.focus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.logging.NPLogger

internal interface SystemMixedPlaybackPort {
    fun allowsMixedPlayback(): Boolean
    fun isPlaying(): Boolean
    /** 本应用此刻占用的媒体声音数，系统给出的播放列表不带应用信息，只能按数量扣掉自己 */
    fun ownMediaPlaybackCount(): Int
    fun pauseForOtherApp()
}

/**
 * ColorOS 打开“多应用同时播放”后，别的应用开始放媒体时系统不再通知任何人失去焦点，应用里关掉混音也收不到信号。
 * 此时改看系统的播放列表：别的媒体声音多出来并持续一会儿就暂停；自己开始播放时再请别的应用让出声音。
 * 只在主线程使用
 */
internal class SystemMixedPlaybackGuard(
    context: Context,
    private val port: SystemMixedPlaybackPort
) : Player.Listener {
    private val context = context.applicationContext
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable(::checkOtherApps)
    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) =
            onMediaCountChanged(configs.mediaCount())
    }

    private var watching = false
    private var lastMediaCount = 0
    /** 播放稳定后别的应用已有的媒体声音数；这些应用不肯让出声音，不能因为它们反复暂停 */
    private var toleratedOthers: Int? = null
    private var stoppedAtMs: Long? = null
    private var yielding = false

    /** 播放器申请焦点之前调用；播放器已经持有焦点时再申请，会让它自己停下来 */
    fun beforePlaybackStart(playWhenReady: Boolean) {
        if (playWhenReady || stoppedJustNow() || !shouldGuard()) return
        if (activeMediaCount() == 0) return
        // 系统只对媒体用途的申请不发通知，不写明用途的申请仍会让别的应用停下
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_UNKNOWN)
            .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({}, handler)
            .build()
        val result = audioManager.requestAudioFocus(request)
        audioManager.abandonAudioFocusRequest(request)
        NPLogger.i(TAG, "asked other apps to stop before playback, result=$result")
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) startWatching() else stopWatching()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (watching && isPlaying) scheduleCheck()
    }

    fun stop() = stopWatching()

    private fun startWatching() {
        if (watching || !shouldGuard()) return
        // 切歌时会短暂停一下，这期间冒出来的声音仍要算作别的应用新开始的
        if (!stoppedJustNow()) toleratedOthers = null
        watching = true
        lastMediaCount = activeMediaCount()
        audioManager.registerAudioPlaybackCallback(callback, handler)
        scheduleCheck()
    }

    private fun stopWatching() {
        stoppedAtMs = if (yielding) null else SystemClock.elapsedRealtime()
        yielding = false
        if (!watching) return
        watching = false
        handler.removeCallbacks(check)
        audioManager.unregisterAudioPlaybackCallback(callback)
    }

    private fun onMediaCountChanged(count: Int) {
        if (count == lastMediaCount) return
        lastMediaCount = count
        scheduleCheck()
    }

    private fun scheduleCheck() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, SETTLE_MS)
    }

    private fun checkOtherApps() {
        // 缓冲时自己的声音也停着，数量对不上，等真正出声后再看
        if (!watching || !port.isPlaying()) return
        val others = (activeMediaCount() - port.ownMediaPlaybackCount()).coerceAtLeast(0)
        val tolerated = toleratedOthers
        toleratedOthers = others
        if (tolerated == null || others <= tolerated || !shouldGuard()) return
        NPLogger.i(TAG, "pause because another app started playing, others=$others before=$tolerated")
        yielding = true
        port.pauseForOtherApp()
    }

    private fun shouldGuard(): Boolean = !port.allowsMixedPlayback() && systemHidesFocusLoss()

    private fun systemHidesFocusLoss(): Boolean = runCatching {
        Settings.System.getInt(context.contentResolver, MULTI_SOUNDS_PLAY, 0) == 1
    }.getOrDefault(false)

    private fun stoppedJustNow(): Boolean =
        stoppedAtMs?.let { SystemClock.elapsedRealtime() - it < SETTLE_MS } == true

    private fun activeMediaCount(): Int = audioManager.activePlaybackConfigurations.mediaCount()

    private fun List<AudioPlaybackConfiguration>.mediaCount(): Int =
        count { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }

    private companion object {
        const val TAG = "NERI-MixedPlayback"
        const val MULTI_SOUNDS_PLAY = "multi_sounds_play"
        /** 提示音和切歌时的新旧声音交叠都比这短 */
        const val SETTLE_MS = 1_000L
    }
}
