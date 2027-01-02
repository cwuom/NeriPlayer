package moe.ouom.neriplayer.core.player.spatial.calibration

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger

/** 用接着的耳机放，用手机自己的麦克风录；录音只在内存里，算完就没有了 */
internal class SystemCalibrationDeck(private val context: Context, private val dispatcher: CoroutineDispatcher) : CalibrationDeck {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** 校准最后一次把音量设成了多少，没设过是负数 */
    private var steady = -1

    /** 上一次放到一半就停了 */
    private var cut = false

    /** 来电、导航这些把声音抢走了 */
    @Volatile
    private var lost = false

    override suspend fun play(sound: LiveSound, volume: Float, into: LiveRecording) = withContext(dispatcher) {
        val layout = if (sound.spatial) AudioFormat.CHANNEL_OUT_5POINT1 else AudioFormat.CHANNEL_OUT_STEREO
        steady = (manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * volume).roundToInt()
        setVolume(steady)
        val input = open { microphone() }
        try {
            val output = open { headphones(attributes(sound.spatial), layout, sound.width) }
            try {
                run(input, output, sound, into)
            } finally {
                output.release()
            }
        } finally {
            input.release()
        }
    }

    private suspend fun run(input: AudioRecord, output: AudioTrack, sound: LiveSound, into: LiveRecording) {
        input.startRecording()
        if (cut) drain(input)
        cut = true
        read(input, into, LiveSound.LEAD)
        output.play()
        into.start = into.recorded.value + LiveSound.LEAD
        var block = ShortArray(0)
        var sent = 0
        while (into.recorded.value < into.until) {
            currentCoroutineContext().ensureActive()
            if (sent == block.size) {
                block = sound.next(CHUNK * 4)
                sent = 0
            }
            val written = output.write(block, sent, block.size - sent, AudioTrack.WRITE_NON_BLOCKING)
            if (written < 0) throw IOException("playback stopped: $written")
            sent += written
            read(input, into, CHUNK)
        }
        cut = false
    }

    /** 蓝牙里还排着没放完的，等它放完，不然会当成周围的杂音 */
    private fun drain(input: AudioRecord) {
        val rest = LiveRecording(FloatArray(CalibrationSweep.RATE * 3 / 2))
        read(input, rest, rest.samples.size)
    }

    private fun read(input: AudioRecord, into: LiveRecording, frames: Int) {
        var left = minOf(frames, into.until - into.recorded.value)
        while (left > 0) {
            if (lost) throw IOException("something else is playing")
            val at = into.recorded.value
            val count = input.read(into.samples, at, left, AudioRecord.READ_BLOCKING)
            if (count <= 0) throw IOException("recording stopped: $count")
            into.recorded.value = at + count
            left -= count
        }
    }

    override suspend fun hold(block: suspend () -> Unit) {
        lost = false
        // 系统悄悄压低音量也会量错，所以宁可停下来
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).setAudioAttributes(attributes(spatial = false))
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener { change -> if (change < 0) lost = true }.build()
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw IOException("something else keeps playing")
        val before = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        steady = -1
        cut = false
        try {
            block()
        } finally {
            // 校准时用户自己又调过的，不去改回来
            if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) == steady) setVolume(before)
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private fun setVolume(level: Int) = try {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    } catch (error: SecurityException) {
        // 勿扰模式下有的系统不让改，就用现在的音量
        NPLogger.w(TAG, "volume stays as it is", error)
    }

    private fun <T> open(create: () -> T): T = try {
        create()
    } catch (error: UnsupportedOperationException) {
        throw NoMicrophoneException(error.toString())
    } catch (error: IllegalArgumentException) {
        throw NoMicrophoneException(error.toString())
    } catch (error: SecurityException) {
        throw NoMicrophoneException(error.toString())
    }

    /** 页面先要到录音权限才会开始，中途也可能在系统设置里被收回 */
    private fun microphone(): AudioRecord {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw NoMicrophoneException("Recording is not allowed")
        val clean = manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(CalibrationSweep.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val input = AudioRecord.Builder()
            .setAudioSource(if (clean) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(format)
            .setBufferSizeInBytes(CalibrationSweep.RATE * Float.SIZE_BYTES)
            .build()
        // 用手机自己的麦克风，免得耳机切到通话模式
        input.preferredDevice = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        return input
    }

    private fun headphones(attributes: AudioAttributes, layout: Int, width: Int): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(CalibrationSweep.RATE).setChannelMask(layout).build()
        val least = AudioTrack.getMinBufferSize(CalibrationSweep.RATE, layout, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(least, CalibrationSweep.RATE / 4 * width * Short.SIZE_BYTES)).build()
    }

    /** 参照那一份不能经过空间音频 */
    private fun attributes(spatial: Boolean): AudioAttributes {
        val builder = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            builder.setSpatializationBehavior(if (spatial) AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO else AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
        }
        return builder.build()
    }

    private companion object {
        const val TAG = "HeadphoneCalibration"
        const val CHUNK = CalibrationSweep.RATE / 40
    }
}
