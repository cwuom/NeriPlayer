package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 用户是不是正在用某个模组
 *
 * 弹窗、复制和打开网页只在用户刚点过这个模组的菜单项或按钮时才允许，放着不管的模组不能自己跳出来。
 * 用户关掉一个弹窗，这一次就算结束，不能换一个接着弹
 */
internal class ModAttention(private val now: () -> Long) {
    private class Use(val running: Int, val until: Long)

    private val uses = ConcurrentHashMap<String, Use>()

    suspend fun <T> during(modId: String, action: suspend () -> T): T {
        change(modId) { Use((it?.running ?: 0) + 1, now() + KEEP_MILLIS) }
        try {
            return action()
        } finally {
            change(modId) { use -> use?.let { Use(it.running - 1, now() + KEEP_MILLIS) } }
        }
    }

    fun require(modId: String) {
        val use = uses[modId]
        if (use == null || use.running <= 0 && now() > use.until) {
            throw IOException("this only works right after the user tapped a menu item or a button of this mod")
        }
    }

    /** 用户关掉了弹窗 */
    fun end(modId: String) {
        uses.remove(modId)
    }

    private fun change(modId: String, next: (Use?) -> Use?) {
        uses.compute(modId) { _, use -> next(use) }
    }

    private companion object {
        const val KEEP_MILLIS = 60_000L
    }
}
