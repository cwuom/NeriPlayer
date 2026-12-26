package moe.ouom.neriplayer.mod.store

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.manifest.ModKind

/** 已安装模组的内存状态。读取是一次 volatile 读，写盘合并后在后台进行 */
internal class ModRegistry(
    private val store: ModStore,
    scope: CoroutineScope,
    private val onChanged: (List<InstalledMod>) -> Unit
) {
    private val state = MutableStateFlow<List<InstalledMod>>(emptyList())
    private val saves = Channel<Unit>(Channel.CONFLATED)

    private val changes = AtomicInteger()

    val mods: StateFlow<List<InstalledMod>> = state.asStateFlow()
    val revision: Int get() = changes.get()

    init {
        scope.launch {
            for (request in saves) {
                try {
                    save()
                } catch (error: IOException) {
                    NPLogger.e("ModRegistry", "mod index could not be saved", error)
                }
            }
        }
    }

    /** 立即写盘，写不进去时抛出。平时的改动合并后在后台写，只有安装需要等到这一步 */
    fun save() = synchronized(saves) { store.saveAll(state.value) }

    /** 看不懂的模组不在 [mods] 里，关掉它们要单独写一次 */
    fun disableForeign() {
        synchronized(saves) { store.disableForeign(state.value) }
    }

    fun load() = publish { store.loadAll() }

    fun find(id: String): InstalledMod? = state.value.firstOrNull { it.id == id }

    fun put(mod: InstalledMod) {
        replace(mod.id) { mod }
    }

    /** 照着现在的那一份写一份新的，中间插不进别的改动。返回换下来的那一份 */
    fun replace(id: String, successor: (InstalledMod?) -> InstalledMod): InstalledMod? {
        var previous: InstalledMod? = null
        edit { mods ->
            val old = mods.firstOrNull { it.id == id }.also { previous = it }
            val mod = successor(old)
            if (old == null) mods + mod else mods.map { if (it.id == id) mod else it }
        }
        return previous
    }

    /** [written] 没能写进磁盘，换回 [previous]。写的这会儿用户收回的权限、拨过的开关照样算数 */
    fun takeBack(written: InstalledMod, previous: InstalledMod?) {
        if (previous == null) return remove(written.id)
        change(written.id) { now ->
            previous.copy(
                enabled = now.enabled,
                activatedAt = now.activatedAt,
                grants = previous.grants - (written.grants - now.grants),
                assisted = if (now.assisted == written.assisted) previous.assisted else now.assisted,
                synced = now.synced,
                lxMode = now.lxMode,
                quality = now.quality
            )
        }
    }

    fun change(id: String, transform: (InstalledMod) -> InstalledMod) = edit { mods ->
        mods.map { if (it.id == id) transform(it) else it }
    }

    fun remove(id: String) = edit { mods -> mods.filterNot { it.id == id } }

    private fun link(mods: List<InstalledMod>): List<InstalledMod> {
        val host = mods.firstOrNull { it.id == BundledMods.LX_HOST } ?: return mods
        val group = ModGroup(host.running, host.grants)
        return mods.map { if (it.manifest.kind == ModKind.Lx) it.copy(group = group, lxMode = host.lxMode) else it }
    }

    private fun edit(transform: (List<InstalledMod>) -> List<InstalledMod>) {
        publish(transform)
        changes.incrementAndGet()
        saves.trySend(Unit)
    }

    /** 先更新钩子表再公布新的列表，看到列表变化的一方查到的钩子就不会是旧的 */
    private fun publish(transform: (List<InstalledMod>) -> List<InstalledMod>) = synchronized(this) {
        val next = link(transform(state.value))
        onChanged(next)
        state.value = next
    }
}
