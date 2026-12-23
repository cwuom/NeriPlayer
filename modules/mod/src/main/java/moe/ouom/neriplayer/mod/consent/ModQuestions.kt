package moe.ouom.neriplayer.mod.consent

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.runtime.ModLogs
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModRegistry

/** 看一项开着没有，以及用户同意以后把它打开 */
internal interface ModSwitches {
    suspend fun isOn(mod: InstalledMod, wish: ModWish): Boolean
    suspend fun turnOn(modId: String, wish: ModWish)
}

/**
 * 模组用到一项关着的权限或选项时，决定要不要问用户
 *
 * 只有 [ModCaller] 在等的时候才问，问过几次和“不再提示”随安装信息一起保存。
 * 回答只能从 [screen] 来，脚本和 AI 工具都没有办法替用户回答
 */
internal class ModQuestions(
    private val registry: ModRegistry, private val screen: ModScreen, private val logs: ModLogs, private val switches: ModSwitches
) {
    private val turn = Mutex()

    /** 这次打开应用以后问过的 */
    private val asked = ConcurrentHashMap.newKeySet<String>()

    /** 返回这一项现在是不是开着。不该问的时候不问，直接是 false */
    suspend fun agree(modId: String, wish: ModWish, reason: String = ""): Boolean {
        val caller = currentCoroutineContext()[ModCaller]
        if (caller == null) return isOn(modId, wish)
        return turn.withLock {
            // 排队的工夫里，前一个回答可能已经把它打开了，也可能让用户不耐烦了
            isOn(modId, wish) || mayAsk(modId, wish, caller) && ask(modId, wish, reason, caller)
        }
    }

    /** 用户愿意重新被问，这次打开应用以后问过的也不算了 */
    fun forget(modId: String, wish: ModWish) {
        asked -= nameOf(modId, wish)
    }

    private fun nameOf(modId: String, wish: ModWish) = "$modId/${wish.key}"

    private suspend fun isOn(modId: String, wish: ModWish): Boolean = registry.find(modId)?.let { switches.isOn(it, wish) } == true

    private fun mayAsk(modId: String, wish: ModWish, caller: ModCaller): Boolean {
        val mod = registry.find(modId)?.takeIf { it.running && ModWish.find(it.manifest, wish.key) != null } ?: return false
        if (wish.key in mod.muted || caller.finished || !screen.visible) return false
        return asked.add(nameOf(modId, wish)) || caller.tapped
    }

    private suspend fun ask(modId: String, wish: ModWish, reason: String, caller: ModCaller): Boolean {
        val mod = registry.find(modId) ?: return false
        val times = (mod.asked[wish.key] ?: 0) + 1
        val answer = screen.consent(ModConsent(mod, wish, tidy(reason), canMute = times >= MUTE_FROM))
        logs.append(modId, 'i', "asked for ${wish.key}: ${answer.name.lowercase()}")
        if (answer == ModConsentAnswer.Allow) {
            switches.turnOn(modId, wish)
            return isOn(modId, wish)
        }
        caller.refused = true
        registry.change(modId) {
            it.copy(
                asked = it.asked + (wish.key to times),
                muted = if (answer == ModConsentAnswer.Never && times >= MUTE_FROM) it.muted + wish.key else it.muted
            )
        }
        return false
    }

    /** 换行、控制字符和改变文字方向的符号都能让一句话看起来像应用自己的说明 */
    private fun tidy(reason: String): String = reason.map { if (it.isWhitespace()) ' ' else it }
        .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.joinToString("").trim()
        .take(MAX_REASON_CHARS).trimEnd(Char::isHighSurrogate)

    private companion object {
        /** 前两次只有同意和拒绝 */
        const val MUTE_FROM = 3
        const val MAX_REASON_CHARS = 120
    }
}
