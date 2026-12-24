package moe.ouom.neriplayer.kmp.playback

import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song

/** 交给播放引擎的一段音频。[token] 每次加载都不同，用来丢掉过期的回调 */
class EngineItem(val token: Long, val song: Song, val stream: ResolvedStream)

/**
 * 真正出声的那一层，iOS 上由 Swift 用 AVFoundation 实现。
 *
 * 核心只在主线程调用；引擎的回调也必须回到主线程
 */
interface AudioEngine {
    /** 换歌期间没有声音，后台可能被系统挂起，引擎要在这里申请后台执行时间并停住旧的声音 */
    fun prepareForLoad()

    fun load(item: EngineItem, startMs: Long, autoplay: Boolean)

    /** 预先接上下一首，做到无缝衔接；null 表示撤掉 */
    fun enqueueNext(item: EngineItem?)

    /** 立刻切到已经接好的下一首 */
    fun skipToEnqueued()

    fun play()
    fun pause()
    fun stop()
    fun seek(positionMs: Long)
    fun setRate(rate: Float)
    fun positionMs(): Long
}

interface AudioEngineListener {
    /** [playing] 为 false 且 [buffering] 为 true 表示在等数据 */
    fun onPlaybackChanged(token: Long, playing: Boolean, buffering: Boolean)

    /** 播放时大约每秒一次 */
    fun onProgress(token: Long, positionMs: Long, durationMs: Long)

    /** 没有接上下一首时，放到了结尾 */
    fun onEnded(token: Long)

    /** 已经自动切到之前接好的 [token] */
    fun onAdvanced(token: Long)

    /** [network] 表示是网络断了或太慢，换一首也一样放不了 */
    fun onFailed(token: Long, message: String, network: Boolean = false)

    /** 被电话或其他应用打断、耳机拔出 */
    fun onInterrupted()
}
