package moe.ouom.neriplayer.kmp.lan

import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.Song

/** 局域网一起听要系统帮忙的事，iOS 上由 Swift 实现。都在主线程上调用，也在主线程上回答 */
interface LanPlatform {
    fun createOutput(listener: LanOutputListener): LanOutput

    /** 打开要分享的声音，知道了格式和总长才算打开。打不开时第一个参数为空，第二个说明原因 */
    fun open(stream: ResolvedStream, onOpened: (LanAudioFile?, String?) -> Unit)

    /** 把封面缩到边长 [pixels] 以内，存成一个 PNG 文件并给出位置；没有封面时为空 */
    fun cover(reference: String, pixels: Int, onReady: (String?) -> Unit)

    /** 本机文件里自带的歌词 */
    fun lyrics(song: Song, onReady: (LyricTexts?) -> Unit)
}

/** 房主手里的一份声音：本机文件，或者还在往缓存里下的 */
interface LanAudioFile {
    val path: String
    val mimeType: String
    val lengthBytes: Long

    /** 从 [offset] 起连着有多少字节可以读；0 表示还没下到，会接着去下；负数表示下不到了。会从别的线程来问 */
    fun available(offset: Long): Long

    /** 不再分享了，正在下的可以停 */
    fun close()
}

/** 一段房间里的声音。房主直接放手里那份 [file]；成员带着口令 [token] 去 [url] 取 */
class LanSound(val mediaId: String, val mimeType: String, val lengthBytes: Long, val url: String, val token: String, val file: LanAudioFile?)

/** 按约好的时刻出声的播放器 */
interface LanOutput {
    /** 换成 [sound] 并停在 [positionMs]，缓冲够了、马上能出声时回答。空表示好了，否则是原因 */
    fun load(sound: LanSound, positionMs: Long, onReady: (String?) -> Unit)

    /** 停下来，准确停在 [positionMs] 并预备好。空表示好了，否则是原因 */
    fun cue(positionMs: Long, onReady: (String?) -> Unit)

    /** 从现在起 [delayMs] 之后，正好从 [positionMs] 用原速出声。正在放时再调一次就是把进度挪过去 */
    fun start(positionMs: Long, delayMs: Long)

    fun pause()

    /** 放下手里的声音 */
    fun clear()

    /** 不再用了 */
    fun close()

    fun setRate(rate: Float)
    fun setGain(gain: Float)
    fun isPlaying(): Boolean
    /** 名字和主播放器的错开：同名又返回不同类型，到 Swift 那边会被改名 */
    fun exactPositionMs(): Double

    /** 已经缓冲到哪 */
    fun bufferedMs(): Long

    /** 还不知道时为 0 */
    fun durationMs(): Long
}

interface LanOutputListener {
    /** 开始、停下，或者知道了时长 */
    fun onOutputChanged()

    /** 数据没跟上，声音断了 */
    fun onOutputStalled()
    fun onOutputEnded()
    fun onOutputFailed()
}
