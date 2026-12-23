@file:Suppress("PackageDirectoryMismatch")

package androidx.media3.common

/** 房间消息里的播放模式和状态用的是 Media3 的数值，两端必须一样 */
object Player {
    const val STATE_IDLE = 1
    const val STATE_BUFFERING = 2
    const val STATE_READY = 3
    const val STATE_ENDED = 4
    const val REPEAT_MODE_OFF = 0
    const val REPEAT_MODE_ONE = 1
    const val REPEAT_MODE_ALL = 2
}
