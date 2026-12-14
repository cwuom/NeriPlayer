package moe.ouom.neriplayer.widget

/**
 * 按 provider 记住桌面上已放置的小部件 id
 *
 * 每次播放发布都要遍历全部 provider，getAppWidgetIds 是同步 Binder 调用。
 * 小部件的增删、恢复和尺寸变化都会先广播给对应 provider，由它在 onReceive 里失效即可。
 */
internal class InstalledWidgetIdCache {
    private val lock = Any()
    private val idsByProvider = HashMap<Class<*>, IntArray>()
    private var generation = 0L

    fun ids(provider: Class<*>, query: () -> IntArray): IntArray {
        val queriedAt = synchronized(lock) {
            idsByProvider[provider]?.let { return it }
            generation
        }
        val ids = query()
        synchronized(lock) {
            // 查询期间收到失效广播时，查到的可能是增删前的 id，不能写回
            if (generation == queriedAt) idsByProvider[provider] = ids
        }
        return ids
    }

    fun invalidate(provider: Class<*>) {
        synchronized(lock) {
            idsByProvider.remove(provider)
            generation++
        }
    }
}
