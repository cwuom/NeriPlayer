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

/** 只有声音的几种采样格式 */
object C {
    const val ENCODING_INVALID = 0
    const val ENCODING_PCM_16BIT = 2
    const val ENCODING_PCM_8BIT = 3
    const val ENCODING_PCM_FLOAT = 4
    const val ENCODING_PCM_24BIT = 21
    const val ENCODING_PCM_32BIT = 22
    const val ENCODING_PCM_16BIT_BIG_ENDIAN = 268_435_456
    const val ENCODING_PCM_24BIT_BIG_ENDIAN = 1_342_177_280
    const val ENCODING_PCM_32BIT_BIG_ENDIAN = 1_610_612_736
}
