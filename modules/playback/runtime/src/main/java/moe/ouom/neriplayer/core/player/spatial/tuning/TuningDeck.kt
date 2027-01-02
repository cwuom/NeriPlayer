package moe.ouom.neriplayer.core.player.spatial.tuning

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationSweep

/** 戴着耳机来回比较时放声音。音量就用用户现在的，不去动它 */
internal class TuningDeck(context: Context, private val dispatcher: CoroutineDispatcher) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile
    private var lost = false

    /** 一直放到取消为止；来电这些把声音抢走了，就抛出来 */
    suspend fun <T> play(mixer: TuningMixer<T>, choice: StateFlow<T>) = withContext(dispatcher) {
        lost = false
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(soundAttributes(spatial = false))
            .setOnAudioFocusChangeListener { change -> if (change < 0) lost = true }.build()
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw IOException("something else keeps playing")
        try {
            run(mixer, choice)
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun <T> run(mixer: TuningMixer<T>, choice: StateFlow<T>) {
        var block = mixer.next(choice.value)
        while (true) {
            val spatial = block.spatial
            val output = soundTrack(spatial, CalibrationSweep.RATE / 10)
            try {
                output.play()
                while (block.spatial == spatial) {
                    currentCoroutineContext().ensureActive()
                    if (lost) throw IOException("something else is playing")
                    val written = output.write(block.samples, 0, block.samples.size)
                    if (written < 0) throw IOException("playback stopped: $written")
                    block = mixer.next(choice.value)
                }
                // 淡出的那一截还在排队，等它放完再关
                delay(DRAIN_MS)
            } finally {
                output.release()
            }
        }
    }

    private companion object {
        const val DRAIN_MS = 120L
    }
}

/** 放一路测试声音，六个声道的经过系统的空间音频；至少排得下 [frames] 帧 */
internal fun soundTrack(spatial: Boolean, frames: Int): AudioTrack {
    val (layout, width) = if (spatial) AudioFormat.CHANNEL_OUT_5POINT1 to TuningLoop.SURROUND else AudioFormat.CHANNEL_OUT_STEREO to TuningLoop.STEREO
    val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(CalibrationSweep.RATE).setChannelMask(layout).build()
    val least = AudioTrack.getMinBufferSize(CalibrationSweep.RATE, layout, AudioFormat.ENCODING_PCM_16BIT)
    return AudioTrack.Builder().setAudioAttributes(soundAttributes(spatial)).setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(maxOf(least, frames * width * Short.SIZE_BYTES)).build()
}

/** 普通立体声那一路是参照，不能经过空间音频 */
internal fun soundAttributes(spatial: Boolean): AudioAttributes {
    val builder = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
        builder.setSpatializationBehavior(if (spatial) AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO else AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
    }
    return builder.build()
}
