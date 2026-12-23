package moe.ouom.neriplayer.mod.runtime

/** 短时间内反复超时或占满内存的模组会被停用，偶尔一次只重启会话 */
internal class ModFaultPolicy(private val now: () -> Long) {
    private val faults = HashMap<String, ArrayDeque<Long>>()

    /** 返回 true 表示应该停用 */
    @Synchronized
    fun record(modId: String): Boolean {
        val history = faults.getOrPut(modId) { ArrayDeque() }
        val current = now()
        while (history.isNotEmpty() && current - history.first() > WINDOW_MILLIS) history.removeFirst()
        history.addLast(current)
        return history.size >= LIMIT
    }

    @Synchronized
    fun reset(modId: String) {
        faults.remove(modId)
    }

    private companion object {
        const val WINDOW_MILLIS = 10L * 60 * 1000
        const val LIMIT = 3
    }
}
