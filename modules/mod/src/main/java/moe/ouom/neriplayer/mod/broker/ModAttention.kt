package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** 谁让模组运行这一次的 */
internal enum class ModTrigger {
    /** 用户点了菜单项或按钮 */
    Tap,

    /** AI 工具在试运行，没有人碰过手机。可以弹窗，因为每个弹窗都等用户回答，但不能动剪贴板和分享 */
    Trial
}

/**
 * 用户是不是正在用某个模组
 *
 * 弹窗、复制和打开网页只在用户刚点过这个模组的菜单项或按钮时才允许，放着不管的模组不能自己跳出来。
 * 用户关掉一个弹窗，这一次就算结束，不能换一个接着弹
 */
internal class ModAttention(private val now: () -> Long) {
    private class Use(val running: Int, val until: Long)

    private val uses = ModTrigger.entries.associateWith { ConcurrentHashMap<String, Use>() }

    suspend fun <T> during(modId: String, trigger: ModTrigger, action: suspend () -> T): T {
        val uses = uses.getValue(trigger)
        uses.compute(modId) { _, use -> Use((use?.running ?: 0) + 1, now() + KEEP_MILLIS) }
        try {
            return action()
        } finally {
            uses.computeIfPresent(modId) { _, use -> Use(use.running - 1, now() + KEEP_MILLIS) }
        }
    }

    /** [silent] 表示不经用户回答就会生效 */
    fun require(modId: String, silent: Boolean) {
        if (isUsing(modId, ModTrigger.Tap)) return
        val trying = isUsing(modId, ModTrigger.Trial)
        if (trying && !silent) return
        throw IOException(
            if (trying) "a run started by an AI tool cannot copy or share, the user has to tap it on the phone"
            else "this only works right after the user tapped a menu item or a button of this mod"
        )
    }

    private fun isUsing(modId: String, trigger: ModTrigger): Boolean =
        uses.getValue(trigger)[modId]?.let { it.running > 0 || now() <= it.until } == true

    /** 用户关掉了弹窗，或者试运行没有等到结果 */
    fun end(modId: String) = uses.values.forEach { it.remove(modId) }

    private companion object {
        const val KEEP_MILLIS = 60_000L
    }
}
