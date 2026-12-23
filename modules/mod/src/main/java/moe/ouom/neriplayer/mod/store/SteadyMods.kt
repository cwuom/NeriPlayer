package moe.ouom.neriplayer.mod.store

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import moe.ouom.neriplayer.mod.manifest.ModContributions

/** 比启动的时限长一点。启动失败的会被停用，标签马上就走，不用等到这个时候 */
private val RESTART_WAIT = 25.seconds

/** 一个模组上一次有内容时的样子。[until] 是最多沿用到什么时候，还没开始重新启动时为空 */
private class LastContent(mod: InstalledMod) {
    private val contributions = mod.contributions
    private val sha256 = mod.sha256
    var until: ComparableTimeMark? = null

    /** 内容还是旧版本的，所以版本也说成旧的。新的登记好了再一起换，界面才不会提前去取 */
    fun over(mod: InstalledMod) = mod.copy(contributions = contributions, sha256 = sha256)
}

/**
 * 刚更新、还没启动好的模组暂时沿用原来的内容，最多 [RESTART_WAIT]
 *
 * 更新以后要等新的脚本说自己有什么，中间会空一小会儿。标签栏跟着空的话，标签会消失再回来，停在那里的用户也被换到了别处
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<List<InstalledMod>>.withoutGaps(clock: TimeSource.WithComparableMarks = TimeSource.Monotonic): Flow<List<InstalledMod>> = flow {
    val last = HashMap<String, LastContent>()
    emitAll(
        transformLatest { mods ->
            // 关掉或卸载过的不再等，重新打开时从头算起
            last.keys.retainAll(mods.filter(InstalledMod::running).mapTo(HashSet(), InstalledMod::id))
            mods.filter { it.running && !it.isBlank }.forEach { last[it.id] = LastContent(it) }
            while (true) {
                val waiting = mods.filter { it.isBlank }.mapNotNull { last[it.id] }
                emit(mods.map { mod -> last[mod.id]?.takeIf { mod.isBlank }?.over(mod) ?: mod })
                // 别的模组有变化时会从头来一遍，每个模组各自记着自己的时限，不会越等越久
                val next = waiting.minOfOrNull { kept -> kept.until ?: (clock.markNow() + RESTART_WAIT).also { kept.until = it } } ?: break
                delay(-next.elapsedNow())
                last.values.removeAll { it.until?.hasPassedNow() == true }
            }
        }
    )
}

/** 还什么都没说。说过自己什么也没有的不算 */
private val InstalledMod.isBlank: Boolean get() = contributions == ModContributions() && declaredBy != sha256
