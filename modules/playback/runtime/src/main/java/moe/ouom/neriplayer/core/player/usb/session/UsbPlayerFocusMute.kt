package moe.ouom.neriplayer.core.player.usb.session

/**
 * 焦点静音的唯一入口：设置焦点和按句柄补发互斥
 * 打开、重配或重新装填会先用旧值准备原生端，状态发布后再补发一次，焦点在途中变化也不会把 DAC 留在静音
 */
internal class UsbPlayerFocusMute(private val applyNative: (handle: Long, muted: Boolean) -> Boolean) {
    private val lock = Any()

    @Volatile
    var suppressed: Boolean = false
        private set

    /** 返回原生调用结果；没有已打开的句柄时只记住焦点状态并返回 null */
    fun set(suppressed: Boolean, liveHandle: () -> Long?): Boolean? = synchronized(lock) {
        this.suppressed = suppressed
        liveHandle()?.takeIf { it != 0L }?.let { handle -> applyNative(handle, suppressed) }
    }

    fun reset() = synchronized(lock) { suppressed = false }

    fun reapply(handle: Long) {
        if (handle == 0L) return
        synchronized(lock) { applyNative(handle, suppressed) }
    }
}
