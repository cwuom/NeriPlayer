package moe.ouom.neriplayer.mod.page

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 首页现在归谁
 *
 * 只看模组列表：关掉、卸载、出错停用和收回权限以后，下一次看就不再是它，应用自己的首页当场回来。
 * 几个模组都想要时先得到许可的那个用，用户在设置里换；用户要回来以后，想要的都不再算，直到他自己再选一个
 */
object ModHomes {
    private const val DECLINED = -1L
    private val RestartWait = 1.seconds

    /** 想要首页也得到了许可的，用户在设置里从它们里面选 */
    fun asking(mods: List<InstalledMod>): List<InstalledMod> = mods.filter { mod ->
        val wanted = mod.contributions.home ?: return@filter false
        mod.running && mod.isGranted(ModPermission.Home) && (wanted.page == null || ModBars.pages(mod).any { it.id == wanted.page.page })
    }

    fun owner(mods: List<InstalledMod>): InstalledMod? =
        asking(mods).filter { it.homeTurn != DECLINED }.minByOrNull { if (it.homeTurn > 0L) it.homeTurn else Long.MAX_VALUE }

    /**
     * 首页归谁，一有变化就再给一次
     *
     * 只有重新开始的模组等它一小会儿，写模组时每存一次才不会闪一下。别的变化都是当场的，首页不能停在关掉的模组上
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun owners(mods: Flow<List<InstalledMod>>, hold: Duration = RestartWait): Flow<InstalledMod?> = flow {
        var last: String? = null
        emitAll(
            mods.transformLatest { installed ->
                if (last?.let { isRestarting(installed, it) } == true) delay(hold)
                val owner = owner(installed)
                last = owner?.id
                emit(owner)
            }
        )
    }

    /** 刚存了新版本，脚本还没来得及再说一遍要什么。关掉、收回权限和它自己说不要了都不算 */
    fun isRestarting(mods: List<InstalledMod>, modId: String): Boolean = mods.any { mod ->
        mod.id == modId && mod.running && mod.isGranted(ModPermission.Home) && mod.contributions == ModContributions()
    }

    /** 第一次想要首页时排到队尾。得到许可和声明的先后不一定，两处都要看 */
    internal fun queued(mod: InstalledMod, now: Long): InstalledMod =
        if (mod.homeTurn == 0L && mod.contributions.home != null && mod.isGranted(ModPermission.Home)) mod.copy(homeTurn = now) else mod

    /** 用户选了 [modId]，为空时把首页要回来 */
    internal fun choose(mods: List<InstalledMod>, modId: String?, now: Long): Map<String, Long> {
        val asking = asking(mods)
        if (modId == null) return asking.associate { it.id to DECLINED }
        val first = mods.map(InstalledMod::homeTurn).filter { it > 0L }.minOrNull() ?: now
        return mapOf(modId to (first - 1).coerceAtLeast(1L))
    }

    /**
     * 按模组说的排一排首页的部分，再藏起它不要的
     *
     * [visible] 是用户自己开着的，按现在的先后。用户关掉的不会因为模组提到就又出现；[ModHomeSpec.order] 里没提到的
     * 跟在提到的后面，先后不变。模组把剩下的全藏起来时不听它的，空着的首页看起来像坏了
     */
    fun arrange(visible: List<String>, spec: ModHomeSpec): List<String> {
        val first = spec.order.distinct().filter(visible::contains)
        val ordered = first + (visible - first.toSet())
        return ordered.filterNot(spec.hidden::contains).ifEmpty { ordered }
    }

    /** 藏起来以后一部分都不剩 */
    fun hidesAll(visible: List<String>, spec: ModHomeSpec): Boolean = visible.isNotEmpty() && visible.all(spec.hidden::contains)
}
