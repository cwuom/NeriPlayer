package moe.ouom.neriplayer.mod.store

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import moe.ouom.neriplayer.mod.manifest.ModContributions

/** 够一个模组重新启动，又不会让早就坏掉的标签一直留着 */
private const val RESTART_WAIT_MILLIS = 5_000L

/**
 * 刚更新、还没启动好的模组暂时沿用原来的内容，最多 [RESTART_WAIT_MILLIS]
 *
 * 更新以后要等新的脚本说自己有什么，中间会空一小会儿。标签栏跟着空的话，标签会消失再回来，停在那里的用户也被换到了别处
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<List<InstalledMod>>.withoutGaps(): Flow<List<InstalledMod>> = flow {
    val last = HashMap<String, ModContributions>()
    emitAll(
        transformLatest { mods ->
            last.keys.retainAll(mods.mapTo(HashSet(), InstalledMod::id))
            mods.filterNot { it.isBlank }.forEach { last[it.id] = it.contributions }
            val restarting = mods.filter { it.running && it.isBlank && it.id in last }.map(InstalledMod::id)
            if (restarting.isNotEmpty()) {
                emit(mods.map { if (it.id in restarting) it.copy(contributions = last.getValue(it.id)) else it })
                delay(RESTART_WAIT_MILLIS)
                last -= restarting.toSet()
            }
            emit(mods)
        }
    )
}

private val InstalledMod.isBlank: Boolean get() = contributions == ModContributions()
