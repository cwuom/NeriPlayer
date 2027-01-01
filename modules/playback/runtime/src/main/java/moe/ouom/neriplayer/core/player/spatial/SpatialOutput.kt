@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.karaoke.device.deviceSignal

/** 系统自带的空间音频：把 5.1 变成耳机里能听出方向的双声道 */
internal interface SpatialOutput {
    /** 这台手机有没有这个功能 */
    val supported: Boolean

    /** 现在接着的耳机能用，用户在系统设置里也开着 */
    val state: StateFlow<Boolean>

    /** 播放线程经常问，只读现成的值 */
    val ready: Boolean get() = state.value

    /** 断开过几次，用来分辨还是原来那次连接，还是重新接上的 */
    val disconnections: Int

    fun canPlay(format: PcmFormat): Boolean

    companion object {
        /** Android 12L 之前的系统没有这个功能 */
        fun of(context: Context): SpatialOutput {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) return NoSpatialOutput
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            return deviceSignal("spatializer") { manager?.let { SystemSpatialOutput(it.spatializer) } } ?: NoSpatialOutput
        }
    }
}

private object NoSpatialOutput : SpatialOutput {
    override val supported = false
    override val state = MutableStateFlow(false)
    override val disconnections = 0
    override fun canPlay(format: PcmFormat) = false
}

@RequiresApi(Build.VERSION_CODES.S_V2)
private class SystemSpatialOutput(private val spatializer: Spatializer) : SpatialOutput, Spatializer.OnSpatializerStateChangedListener {
    private val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    override val supported = spatializer.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE
    override val state = MutableStateFlow(spatializer.isAvailable && spatializer.isEnabled)

    @Volatile
    override var disconnections = 0
        private set

    init {
        // 换耳机、在系统设置里开关时系统会通知；回调只记一个值，不用另开线程
        if (supported) spatializer.addOnSpatializerStateChangedListener(Runnable::run, this)
    }

    override fun canPlay(format: PcmFormat): Boolean = ready && deviceSignal("spatial format") {
        val surround = AudioFormat.Builder()
            .setEncoding(format.encoding)
            .setSampleRate(format.sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
            .build()
        spatializer.canBeSpatialized(music, surround)
    } == true

    override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) = refresh()

    override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) = refresh()

    @Synchronized
    private fun refresh() {
        val now = spatializer.isAvailable && spatializer.isEnabled
        if (state.value && !now) disconnections++
        state.value = now
    }
}
