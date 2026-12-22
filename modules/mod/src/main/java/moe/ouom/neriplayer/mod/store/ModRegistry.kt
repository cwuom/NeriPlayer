package moe.ouom.neriplayer.mod.store

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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

    fun load() {
        state.value = link(store.loadAll())
        synchronized(this) { onChanged(state.value) }
    }

    fun find(id: String): InstalledMod? = state.value.firstOrNull { it.id == id }

    fun put(mod: InstalledMod) {
        state.update { mods ->
            link(if (mods.any { it.id == mod.id }) mods.map { if (it.id == mod.id) mod else it } else mods + mod)
        }
        saved()
    }

    fun change(id: String, transform: (InstalledMod) -> InstalledMod) {
        state.update { mods -> link(mods.map { if (it.id == id) transform(it) else it }) }
        saved()
    }

    private fun link(mods: List<InstalledMod>): List<InstalledMod> {
        val host = mods.firstOrNull { it.id == BundledMods.LX_HOST } ?: return mods
        val group = ModGroup(host.running, host.grants)
        return mods.map { if (it.manifest.kind == ModKind.Lx) it.copy(group = group, lxMode = host.lxMode) else it }
    }

    private fun saved() {
        changes.incrementAndGet()
        // 锁内重新取值，并发修改时最后一次回调看到的一定是最新状态
        synchronized(this) { onChanged(state.value) }
        saves.trySend(Unit)
    }

    fun remove(id: String) {
        state.update { mods -> mods.filterNot { it.id == id } }
        saved()
    }
}
