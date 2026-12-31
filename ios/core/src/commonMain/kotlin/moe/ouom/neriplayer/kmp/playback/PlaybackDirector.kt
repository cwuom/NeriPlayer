package moe.ouom.neriplayer.kmp.playback

import moe.ouom.neriplayer.kmp.model.Song

/**
 * 局域网一起听时接管播放器：用户的每个操作只转告房间，等房间答复了才显示出来，本机的 [AudioEngine] 停用。
 *
 * 和 [PlaybackRoom] 不同，那边是先在这台设备上做，再告诉房间
 */
internal interface PlaybackDirector {
    fun positionMs(): Long

    /** 现在能不能拖进度 */
    val canSeek: Boolean get() = true

    fun play(songs: List<Song>, startIndex: Int, shuffled: Boolean)

    /** 队列留着，换成放这一首 */
    fun playNow(song: Song)
    fun toggle()
    fun resume()
    fun pause()
    fun step(direction: Int)
    fun select(index: Int)
    fun seek(positionMs: Long)

    /** 返回房间没收的有几首，[append] 也一样 */
    fun insertNext(songs: List<Song>): Int
    fun append(songs: List<Song>): Int

    /** 这些歌不在队列里的时候，能不能都加进去 */
    fun canAppend(songs: List<Song>): Boolean = true
    fun move(from: Int, to: Int)

    /** 把队列里的这几首挪到当前歌后面 */
    fun moveNext(keys: List<String>)
    fun remove(keys: Set<String>)
    fun setRepeat(mode: RepeatMode)
    fun setShuffled(isOn: Boolean)

    /** 这些歌的歌名或封面改了 */
    fun refresh(songs: List<Song>)

    /** 来电、拔耳机：这台设备必须马上停 */
    fun interrupt()

    /** 来电结束，接着放 */
    fun recover()

    /** 来电时没有在放的，结束后要不要也 [recover] */
    val recoversWhenIdle: Boolean get() = false

    /** 定时到点 */
    fun sleep()
}
