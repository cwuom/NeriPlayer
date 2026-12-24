package moe.ouom.neriplayer.kmp.playback

import moe.ouom.neriplayer.kmp.model.Song

/** 用户在这台设备上做的操作，一起听时要告诉房间 */
internal enum class LocalAction { PLAY_LIST, JUMP, NEXT, PREVIOUS, PLAY, PAUSE, SEEK, MODE, QUEUE }

/**
 * 一起听时播放器和房间的约定。没在房间里时，播放器不会多问一句。
 *
 * 房间发来的指令走 [PlayerController] 里带 Room 的那几个方法，不会再传回房间
 */
internal interface PlaybackRoom {
    val isActive: Boolean

    /** 房主说了算；听众的进度跟着房间走 */
    val isController: Boolean

    /** 当前用户能不能操作，[song] 是准备放的那首。不能时由房间给出提示 */
    fun allows(song: Song? = null): Boolean

    /** 当前用户能不能操作，只看一眼，不给提示 */
    val acceptsControl: Boolean get() = isController

    fun onAction(action: LocalAction, state: PlayerState, positionMs: Long)

    /** 一首放完了，接下来放哪首由房间决定 */
    fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long)

    /** 来电、拔耳机这类原因让听众的声音停了，房间还在继续 */
    fun onSafetyPause()

    /** 听众从上面那种暂停里恢复：要先问房间现在放到哪。返回 true 表示已经在问，播放器先别动 */
    fun resumesFromSafetyPause(): Boolean
}

/** 自己放不了这首，房主的播放地址还没到 */
internal class AwaitsRoomStreamException : Exception("waiting for the stream shared by the host")
