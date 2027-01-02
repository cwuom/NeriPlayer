package moe.ouom.neriplayer.mod.runtime

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 应用侧的钩子入口
 *
 * 播放链路会频繁经过这里，所以先查一个位掩码：没有模组订阅时只有一次 volatile 读，
 * 不构造参数，也不切线程
 */
class ModHooks internal constructor(
    private val scope: CoroutineScope,
    private val runtime: ModRuntime,
    private val logs: ModLogs
) {
    @Volatile
    private var mask = 0L

    @Volatile
    private var subscribers: Map<ModHook, List<String>> = emptyMap()

    internal fun update(mods: List<InstalledMod>) {
        val table = HashMap<ModHook, MutableList<String>>()
        for (mod in mods) {
            if (!mod.running) continue
            for (name in mod.contributions.events + mod.contributions.hooks) {
                val hook = ModHook.find(name) ?: continue
                if (mod.isGranted(hook.permission)) table.getOrPut(hook) { ArrayList() }.add(mod.id)
            }
        }
        subscribers = table
        mask = table.keys.fold(0L) { bits, hook -> bits or hook.bit }
    }

    fun isActive(hook: ModHook): Boolean = mask and hook.bit != 0L

    /** 订阅了 [hook] 的模组，按先后顺序 */
    fun listeners(hook: ModHook): List<String> = subscribers[hook].orEmpty()

    /** 通知，不等待结果 */
    fun emit(hook: ModHook, value: () -> JsonElement) {
        if (isActive(hook)) tell(listeners(hook), hook, value())
    }

    /** 只通知 [modIds] 里还订阅着 [hook] 的 */
    internal fun tell(modIds: List<String>, hook: ModHook, payload: JsonElement) = modIds.forEach { modId ->
        scope.launch { if (subscribes(modId, hook)) guarded(modId, hook) { runtime.emit(modId, hook.id, payload) } }
    }

    /**
     * 等模组回答的工夫，用户可能关掉了它或收回了权限。轮到它时要重新看一眼，它答完也要再看一眼，
     * 收回权限以后才到的回答不算数
     */
    internal fun subscribes(modId: String, hook: ModHook): Boolean = subscribers[hook]?.contains(modId) == true

    /**
     * 依次交给每个订阅者，单个模组失败或超时只跳过它自己。后面的模组还在想的时候，前面改过内容的那个被收回了权限，
     * 就分不清哪些是它改的了，整个回到 [start]
     *
     * [question] 把当前值写成交给模组的样子，[read] 把回答并进当前值，回答的形状不对时原样返回当前值
     */
    suspend fun <T : Any> fold(
        hook: ModHook,
        start: T,
        timeoutMillis: Long,
        question: (T) -> JsonElement,
        read: suspend (modId: String, current: T, answer: JsonElement) -> T
    ): T {
        if (!isActive(hook)) return start
        var current = start
        val changedBy = ArrayList<String>(2)
        for (modId in subscribers[hook].orEmpty()) {
            if (!subscribes(modId, hook)) continue
            val before = current
            current = guarded(modId, hook) {
                val answer = runtime.invoke(modId, hook.id, question(before), timeoutMillis)
                if (answer == JsonNull || !subscribes(modId, hook)) before else read(modId, before, answer)
            } ?: before
            if (current !== before) changedBy += modId
        }
        return if (changedBy.all { subscribes(it, hook) }) current else start
    }

    suspend fun transform(
        hook: ModHook,
        value: JsonElement,
        timeoutMillis: Long,
        merge: (current: JsonElement, answer: JsonElement) -> JsonElement
    ): JsonElement = fold(hook, value, timeoutMillis, { it }) { _, current, answer -> merge(current, answer) }

    /** 逐个询问，返回第一个能用的答案。[read] 抛出 IOException 表示这个答案不可用，继续问下一个 */
    suspend fun <T : Any> firstAnswer(
        hook: ModHook,
        value: JsonElement,
        timeoutMillis: Long,
        read: suspend (modId: String, answer: JsonElement) -> T?
    ): T? {
        if (!isActive(hook)) return null
        for (modId in subscribers[hook].orEmpty()) {
            if (!subscribes(modId, hook)) continue
            guarded(modId, hook) {
                val answer = runtime.invoke(modId, hook.id, value, timeoutMillis)
                // 读回答时可能还要去找歌，找完再看一眼
                if (answer == JsonNull || !subscribes(modId, hook)) null else read(modId, answer)?.takeIf { subscribes(modId, hook) }
            }?.let { return it }
        }
        return null
    }

    private suspend fun <T> guarded(modId: String, hook: ModHook, call: suspend () -> T): T? = try {
        call()
    } catch (error: IOException) {
        val position = (error as? ModCallException)?.at?.let { " ($it)" }.orEmpty()
        logs.append(modId, 'w', "${hook.id} failed: ${error.message}$position")
        null
    }
}
