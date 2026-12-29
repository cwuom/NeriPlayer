package moe.ouom.neriplayer.platform.recognition.session

import java.io.IOException
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip

/** 识别流程对外部的全部依赖，测试里换成假的 */
interface SongRecognitionPorts {
    suspend fun recognize(clip: RecognitionClip): RecognitionOutcome

    /** 读不出声音时抛 [IOException] */
    suspend fun loadFile(uri: String, maxSeconds: Int): RecognitionClip

    val player: RecognitionPlayer
}

/** 应用自己的播放器。用麦克风时它正放着歌，听到的就是自己 */
interface RecognitionPlayer {
    /** 一起听期间暂停本机会连带暂停整个房间，不去动它 */
    val shared: Boolean

    /** 用户要它放着；歌还在加载、刚点了暂停正在淡出，都按用户的意思算 */
    val wanted: Boolean

    /** 真的在出声；暂停有淡出，过一会儿才变成 false */
    val sounding: StateFlow<Boolean>

    /**
     * 播放器此刻的处境：被操作过几次、声音往哪里放。
     *
     * 识别前后不一样，就说明用户、睡眠定时器或车机又动过它，或者耳机被拔掉了，不能再替用户接着放。
     */
    val standing: Any

    fun pause()

    fun resume()
}
