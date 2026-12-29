package moe.ouom.neriplayer.platform.recognition.session

import java.io.IOException

/** 一路正在响的声音：麦克风，或者其他应用放出来的声音 */
interface LiveAudio {
    val sampleRate: Int

    /**
     * 一块一块交出单声道采样；[onAudio] 返回后数组会被改写，要留就自己复制。
     *
     * [onAudio] 返回 false 表示已经够了，这时要马上放开设备，然后一直等到协程被取消。
     * 协程取消时立刻放开设备；声音那头主动结束（用户在通知里点了停止）时正常返回；
     * 打不开或中途断掉时抛 [LiveAudioException]。
     */
    suspend fun listen(onAudio: (samples: FloatArray, count: Int) -> Boolean)
}

class LiveAudioException(message: String, cause: Throwable? = null) : IOException(message, cause)
