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
    /** 播放器出声时占用的媒体声音数；系统给出的播放列表不带应用信息，只能按数量扣掉自己 */
    fun playerSoundCount(): Int
    /** 后台保活用的静音，播放器没出声时也在列表里 */
    fun silentAnchorCount(): Int
    /** 播放器暂停后仍占着焦点，不先交出来，请别人停下时会连自己一起停掉 */
    fun givePlayerFocusBack()
    /** 排在此前给播放器的指令之后、之后的指令之前执行 */
    fun runInPlayerOrder(action: () -> Unit)
    /** USB 独占自己申请的焦点，此时再请别人停下会先停掉自己 */
    fun holdsUsbFocus(): Boolean
    fun pauseForOtherApp()
}

/**
 * ColorOS 打开“多应用同时播放”后，别的应用开始放媒体时系统不再通知任何人失去焦点，应用里关掉混音也收不到信号。
 * 此时改看系统的播放列表：别的媒体声音多出来并持续一会儿就暂停；自己开始播放时再请别的应用让出声音。
 * 普通输出和 USB 独占都要盯着：两者在关掉混音后都不该和别的应用一起响。
 * 除了排队发出的请求，只在主线程使用
 */
internal class SystemMixedPlaybackGuard(
    context: Context,
    private val port: SystemMixedPlaybackPort
) : Player.Listener {
    private val context = context.applicationContext
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val confirm = Runnable(::confirmOwnSound)
    private val pauseCheck = Runnable(::pauseIfOthersKeepPlaying)
    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) =
            onMediaCountChanged(configs.mediaCount())
    }

    private var watching = false
    private var lastMediaCount = 0
    /** 开始播放时别的应用已有的媒体声音数，之后只随它们停下而减少；不肯让出声音的应用不能让音乐反复暂停 */
    private var toleratedOthers = 0
    /** 上次确认过的 [toleratedOthers]；自己的声音先于播放状态停下时会少算一个，要退回到这个值 */
    private var confirmedTolerated = 0
    /** 自己的声音已经出现在播放列表里，可以从总数里扣掉 */
    private var ownSoundCounted = false
    private var pauseCheckPending = false
    private var othersBeforeStart: Int? = null
    private var stoppedAtMs: Long? = null
    private var yielding = false
    /** 请求排队期间可能已经暂停或换了一次播放，编号对不上就不再发出 */
    @Volatile
    private var currentAsk = 0

    /** 播放器申请焦点之前调用；播放器的焦点会先交出来，调用方要随后重新下发焦点策略 */
    fun beforePlaybackStart(playWhenReady: Boolean) {
        if (playWhenReady || !systemCanHideFocusLoss()) return
        // 播放器还没出声，此刻的声音都来自别的应用
        val others = othersWhileSilent(activeMediaCount())
        othersBeforeStart = others
        if (others == 0 || !shouldGuard()) return
        port.givePlayerFocusBack()
        queueAsk()
    }

    /** 播放途中关掉混音，播放器即将第一次申请焦点时调用 */
    fun beforePlayerTakesFocus() {
        if (!watching || !shouldGuard()) return
        val own = if (port.isPlaying()) port.playerSoundCount() else 0
        if (othersWhileSilent(activeMediaCount()) > own) queueAsk()
    }

    private fun queueAsk() {
        val ask = currentAsk + 1
        currentAsk = ask
        port.runInPlayerOrder {
            if (ask == currentAsk && shouldGuard() && !port.holdsUsbFocus()) askOtherAppsToStop()
        }
    }

    private fun askOtherAppsToStop() {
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
        NPLogger.i(TAG, "asked other apps to stop, granted=${result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED}")
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) startWatching() else stopWatching()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!watching) return
        if (isPlaying) scheduleConfirm() else forgetOwnSound()
    }

    fun stop() = stopWatching()

    private fun startWatching() {
        // 播放途中也可能打开系统开关或关掉混音，所以先一直记着数量，要暂停时再看开关
        if (watching || !systemCanHideFocusLoss()) return
        lastMediaCount = activeMediaCount()
        // 切歌时会短暂停一下，这期间冒出来的声音仍要算作别的应用新开始的
        if (!stoppedJustNow()) toleratedOthers = othersBeforeStart ?: Int.MAX_VALUE
        lowerTolerated(othersWhileSilent(lastMediaCount))
        confirmedTolerated = toleratedOthers
        othersBeforeStart = null
        watching = true
        audioManager.registerAudioPlaybackCallback(callback, handler)
        scheduleConfirm()
    }

    private fun stopWatching() {
        currentAsk += 1
        stoppedAtMs = if (yielding) null else SystemClock.elapsedRealtime()
        yielding = false
        if (!watching) return
        watching = false
        forgetOwnSound()
        audioManager.unregisterAudioPlaybackCallback(callback)
    }

    private fun onMediaCountChanged(count: Int) {
        if (count == lastMediaCount) return
        lastMediaCount = count
        if (!ownSoundCounted) {
            // 自己的声音可能还没出现，扣掉它会少算别的应用
            lowerTolerated(othersWhileSilent(count))
            return
        }
        val others = othersWhilePlaying(count)
        if (others < toleratedOthers) scheduleConfirm()
        lowerTolerated(others)
        updatePauseCheck(others)
    }

    private fun scheduleConfirm() {
        handler.removeCallbacks(confirm)
        handler.postDelayed(confirm, SETTLE_MS)
    }

    private fun confirmOwnSound() {
        // 缓冲时自己的声音也停着，数量对不上，等真正出声后再看
        if (!port.isPlaying()) return
        ownSoundCounted = true
        val others = othersWhilePlaying(activeMediaCount())
        lowerTolerated(others)
        confirmedTolerated = toleratedOthers
        updatePauseCheck(others)
    }

    /** 从第一次多出声音时开始计时，只有多出的声音全都停下才取消，别的声音时有时无不影响 */
    private fun updatePauseCheck(others: Int) {
        if (others <= toleratedOthers) {
            cancelPauseCheck()
        } else if (!pauseCheckPending) {
            pauseCheckPending = true
            handler.postDelayed(pauseCheck, SETTLE_MS)
        }
    }

    private fun cancelPauseCheck() {
        pauseCheckPending = false
        handler.removeCallbacks(pauseCheck)
    }

    private fun forgetOwnSound() {
        handler.removeCallbacks(confirm)
        cancelPauseCheck()
        ownSoundCounted = false
        toleratedOthers = confirmedTolerated
        lowerTolerated(othersWhileSilent(activeMediaCount()))
    }

    private fun pauseIfOthersKeepPlaying() {
        pauseCheckPending = false
        val others = othersWhilePlaying(activeMediaCount())
        val before = toleratedOthers
        if (!port.isPlaying() || others <= before) return
        toleratedOthers = others
        confirmedTolerated = others
        if (!shouldGuard()) return
        NPLogger.i(TAG, "pause because another app started playing, others=$others before=$before")
        yielding = true
        port.pauseForOtherApp()
    }

    private fun lowerTolerated(others: Int) {
        toleratedOthers = minOf(toleratedOthers, others)
    }

    private fun othersWhileSilent(mediaCount: Int): Int =
        (mediaCount - port.silentAnchorCount()).coerceAtLeast(0)

    private fun othersWhilePlaying(mediaCount: Int): Int =
        (othersWhileSilent(mediaCount) - port.playerSoundCount()).coerceAtLeast(0)

    private fun shouldGuard(): Boolean = !port.allowsMixedPlayback() && systemSwitch() == "1"

    /** 没有这个开关的系统会照常通知失去焦点，用不着盯着播放列表 */
    private fun systemCanHideFocusLoss(): Boolean = systemSwitch() != null

    private fun systemSwitch(): String? = runCatching {
        Settings.System.getString(context.contentResolver, MULTI_SOUNDS_PLAY)
    }.getOrNull()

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
