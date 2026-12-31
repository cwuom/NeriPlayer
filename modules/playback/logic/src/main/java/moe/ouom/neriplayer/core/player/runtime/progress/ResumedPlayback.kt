package moe.ouom.neriplayer.core.player.runtime.progress

import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.data.model.SongItem

/** 这次播放没有从头开始，而是从记下的 [positionMs] 接着放。[decidedAtMs] 是定下来的时刻，开机以来的毫秒数 */
class ResumedPlayback(val song: SongItem, val positionMs: Long, val decidedAtMs: Long) {
    private val announced = AtomicBoolean()

    /** 只有第一次问时为 true，播放页关掉再打开也不会重复提示 */
    fun announceOnce(): Boolean = announced.compareAndSet(false, true)
}
