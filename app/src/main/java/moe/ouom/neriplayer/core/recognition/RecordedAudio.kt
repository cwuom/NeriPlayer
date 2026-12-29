package moe.ouom.neriplayer.core.recognition

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.recognition.session.LiveAudio
import moe.ouom.neriplayer.platform.recognition.session.LiveAudioException

/** 所有设备都保证支持的录音采样率 */
internal const val RECORD_RATE = 44_100
private const val BLOCK_SAMPLES = 2_048

/** 系统缓冲留得宽一些，界面卡一下也不会丢声音 */
private const val BUFFER_BYTES = RECORD_RATE * Short.SIZE_BYTES
private const val POLL_MS = 15L

private val recordFormat: AudioFormat = AudioFormat.Builder()
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
    .setSampleRate(RECORD_RATE)
    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
    .build()

/**
 * 麦克风。用语音识别这一路：系统规定它默认不做降噪和自动增益，音乐不会被当成噪声压掉。
 *
 * 调用前要已经拿到录音权限；没有权限时在 [LiveAudio.listen] 里报错。
 */
internal fun microphoneAudio(): LiveAudio = RecordedAudio {
    setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
}

/** 其他应用放出来的声音。不录本应用自己的，正在放的歌没有识别的必要 */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun playbackAudio(projection: MediaProjection): LiveAudio = RecordedAudio {
    setAudioPlaybackCaptureConfig(
        AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())
            .build()
    )
}

private class RecordedAudio(private val chooseSource: AudioRecord.Builder.() -> Unit) : LiveAudio {
    override val sampleRate: Int = RECORD_RATE

    override suspend fun listen(onAudio: (samples: FloatArray, count: Int) -> Boolean) {
        withContext(Dispatchers.IO) {
            val record = open()
            try {
                start(record)
                pump(record, onAudio)
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }
        awaitCancellation()
    }

    /** 不用阻塞读取：设备被占住时它会一直等下去，取消不了 */
    private suspend fun pump(record: AudioRecord, onAudio: (FloatArray, Int) -> Boolean) {
        val pcm = ShortArray(BLOCK_SAMPLES)
        val samples = FloatArray(BLOCK_SAMPLES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = record.read(pcm, 0, pcm.size, AudioRecord.READ_NON_BLOCKING)
            if (count < 0) throw LiveAudioException("Recording stopped with error $count")
            if (count == 0) {
                delay(POLL_MS)
                continue
            }
            for (index in 0 until count) samples[index] = pcm[index] / 32_768f
            if (!onAudio(samples, count)) return
        }
    }

    private fun open(): AudioRecord = try {
        AudioRecord.Builder().apply(chooseSource).setAudioFormat(recordFormat).setBufferSizeInBytes(BUFFER_BYTES).build()
    } catch (error: SecurityException) {
        // 权限可以随时在系统设置里收回
        throw LiveAudioException("Recording is not permitted", error)
    } catch (error: RuntimeException) {
        // 设备被占用或者不支持这些参数，各厂商抛的异常不一样
        throw LiveAudioException("Could not open the recorder", error)
    }

    private fun start(record: AudioRecord) {
        try {
            record.startRecording()
        } catch (error: IllegalStateException) {
            throw LiveAudioException("Could not start the recorder", error)
        }
        // 麦克风被通话等占着时不抛异常，只是不开始
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw LiveAudioException("Recording did not start")
    }
}
