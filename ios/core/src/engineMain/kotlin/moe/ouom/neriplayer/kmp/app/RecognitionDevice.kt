package moe.ouom.neriplayer.kmp.app

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.session.LiveAudio
import moe.ouom.neriplayer.platform.recognition.session.LiveAudioException

/** 录音和读文件由系统那一侧做，声音一块一块交给 [RecognitionSink] */
interface RecognitionDevice {
    /** 权限已经拿到了。打不开时调用 [RecognitionSink.fail] */
    fun openMicrophone(sink: RecognitionSink)

    /** 放开麦克风，没开着时也会调用。都收拾好了再调用 [onClosed]，不限线程 */
    fun closeMicrophone(onClosed: () -> Unit)

    /** 从头读最多 [seconds] 秒，读完调用 [RecognitionSink.finish] */
    fun readFile(path: String, seconds: Int, sink: RecognitionSink)
}

/** 接收单声道声音，每秒 [SAMPLE_RATE] 个采样，值在 -1 到 1 之间。可以在任何一条线程上调用，但一次只能有一条 */
class RecognitionSink internal constructor(
    private val take: (samples: FloatArray, count: Int) -> Boolean,
    private val ended: CompletableDeferred<Unit>
) {
    /** 返回 false 表示已经够了，这时要马上放开麦克风，后面的不用再交 */
    fun add(samples: FloatArray, count: Int): Boolean = take(samples, count)

    /** 声音那头正常结束了 */
    fun finish() {
        ended.complete(Unit)
    }

    /** 打不开，或者中途断了 */
    fun fail(reason: String) {
        ended.completeExceptionally(LiveAudioException(reason))
    }

    companion object {
        /** 指纹只看 4 kHz 以下的声音，录得再细也用不上 */
        const val SAMPLE_RATE = 16_000
    }
}

internal class DeviceMicrophone(private val device: RecognitionDevice) : LiveAudio {
    private val isOpen = MutableStateFlow(false)

    override val sampleRate: Int = RecognitionSink.SAMPLE_RATE

    override suspend fun listen(onAudio: (samples: FloatArray, count: Int) -> Boolean) {
        val ended = CompletableDeferred<Unit>()
        isOpen.value = true
        try {
            device.openMicrophone(RecognitionSink(onAudio, ended))
            ended.await()
        } finally {
            withContext(NonCancellable) {
                val closed = CompletableDeferred<Unit>()
                device.closeMicrophone { closed.complete(Unit) }
                closed.await()
                isOpen.value = false
            }
        }
    }

    /** 录音时系统会换一套声音设置，换回来以后才能接着放歌 */
    suspend fun awaitClosed() {
        isOpen.first { !it }
    }
}

internal suspend fun RecognitionDevice.clipOf(path: String, seconds: Int): RecognitionClip {
    val samples = FloatArray(seconds * RecognitionSink.SAMPLE_RATE)
    var size = 0
    val ended = CompletableDeferred<Unit>()
    readFile(path, seconds, RecognitionSink({ block, count ->
        val taken = minOf(count, samples.size - size)
        block.copyInto(samples, size, 0, taken)
        size += taken
        size < samples.size
    }, ended))
    ended.await()
    if (size == 0) throw IOException("The file has no sound")
    return RecognitionClip(samples.copyOf(size), RecognitionSink.SAMPLE_RATE)
}
