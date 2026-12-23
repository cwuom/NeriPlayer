package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.mod.store.InstalledMod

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
 * 用户关掉一个弹窗，这一次就算结束，不能换一个接着弹。脚本可能还在运行，是谁让它运行的要一直记着
 */
internal class ModAttention(private val now: () -> Long) {
    /** [dismissed] 表示用户已经关掉了，不能再弹 */
    private class Use(val running: Int, val until: Long, val dismissed: Boolean = false)

    /** 同时要问几件事时排队 */
    private val turn = Mutex()

    private val uses = ModTrigger.entries.associateWith { ConcurrentHashMap<String, Use>() }

    suspend fun <T> during(modId: String, trigger: ModTrigger, action: suspend () -> T): T {
        val uses = uses.getValue(trigger)
        uses.compute(modId) { _, use -> Use((use?.running ?: 0) + 1, now() + KEEP_MILLIS) }
        try {
            return action()
        } catch (left: CancellationException) {
            // 试运行没有等到结果，后面再弹什么都不算数了
            if (trigger == ModTrigger.Trial) dismiss(uses, modId)
            throw left
        } finally {
            uses.computeIfPresent(modId) { _, use -> Use(use.running - 1, now() + KEEP_MILLIS, use.dismissed) }
        }
    }

    /** [silent] 表示不经用户回答就会生效 */
    fun require(modId: String, silent: Boolean) {
        if (silent) refuseWhileTried(modId)
        val trying = isUsing(modId, ModTrigger.Trial)
        // 点过以后留给用户的那一分钟，不能被 AI 的试运行借去用
        if (isRunning(modId, ModTrigger.Tap) || (!trying && mayShow(modId, ModTrigger.Tap))) return
        if (!silent && mayShow(modId, ModTrigger.Trial)) return
        throw IOException(
            if (trying && silent) "a run started by an AI tool cannot copy or share, the user has to tap it on the phone"
            else "this only works right after the user tapped a menu item or a button of this mod"
        )
    }

    /** 往账号里写不经用户回答就会生效，也不会问，所以 AI 工具的试运行不能做，刚点过也不行 */
    fun requirePerson(modId: String) {
        refuseWhileTried(modId)
        if (isUsing(modId, ModTrigger.Trial) && !isRunning(modId, ModTrigger.Tap)) {
            throw IOException("a run started by an AI tool cannot change an account, the user has to tap it on the phone")
        }
    }

    /**
     * 试运行还没结束时用户也点了一下，这时分不出请求是哪一边发的，不用用户回答的事就都不做。
     * 等试运行结束，用户再点一次就行
     */
    private fun refuseWhileTried(modId: String) {
        val trying = uses.getValue(ModTrigger.Trial)[modId].let { it != null && it.running > 0 }
        if (trying && isRunning(modId, ModTrigger.Tap)) throw IOException("an AI tool is trying this mod right now, tap again when it is done")
    }

    /** 轮到以后再看一次用户还在不在用，前一个被关掉的话后面的就不问了。[question] 得到空表示用户关掉了，这一次就到此为止 */
    suspend fun <T : Any> ask(modId: String, question: suspend () -> T?): T? {
        require(modId, silent = false)
        return turn.withLock {
            require(modId, silent = false)
            question().also { if (it == null) end(modId) }
        }
    }

    /** 从账号里删东西之前问一次 */
    suspend fun confirm(mod: InstalledMod, screen: ModScreen, removal: ModRemoval) {
        ask(mod.id) { Unit.takeIf { screen.confirmRemoval(mod.manifest.name, removal) } } ?: throw ModDeclinedException()
    }

    /** 正在运行，用户也没有关掉它的弹窗 */
    private fun isRunning(modId: String, trigger: ModTrigger): Boolean =
        uses.getValue(trigger)[modId].let { it != null && it.running > 0 && !it.dismissed }

    /** 正在运行或者刚运行完，关掉了弹窗也算 */
    private fun isUsing(modId: String, trigger: ModTrigger): Boolean =
        uses.getValue(trigger)[modId].let { it != null && (it.running > 0 || it.until >= now()) }

    private fun mayShow(modId: String, trigger: ModTrigger): Boolean =
        isUsing(modId, trigger) && uses.getValue(trigger)[modId]?.dismissed == false

    /** 用户关掉了弹窗 */
    fun end(modId: String) = uses.values.forEach { dismiss(it, modId) }

    private fun dismiss(uses: ConcurrentHashMap<String, Use>, modId: String) {
        uses.computeIfPresent(modId) { _, use -> Use(use.running, use.until, dismissed = true) }
    }

    private companion object {
        const val KEEP_MILLIS = 60_000L
    }
}
