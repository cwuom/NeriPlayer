package moe.ouom.neriplayer.core.player.state

/** 播放状态落盘的节流时钟：周期性保存与显式保存共用同一个"上次落盘时间" */
internal class PlaybackStatePersistClock {
    @Volatile
    var lastPersistAtMs: Long = 0L
        private set

    fun reset() {
        lastPersistAtMs = 0L
    }

    fun markPersisted(nowMs: Long) {
        lastPersistAtMs = nowMs
    }

    /** 距上次落盘不足 [intervalMs] 时返回 false；否则记录本次时间并返回 true */
    fun tryStartPeriodicPersist(nowMs: Long, intervalMs: Long): Boolean {
        if (nowMs - lastPersistAtMs < intervalMs) return false
        lastPersistAtMs = nowMs
        return true
    }
}
