package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ModHomes
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 首页现在听哪个模组的。[page] 不为空时整个换成它的页面，为空时只是排一排应用自己的首页 */
@Immutable
internal data class HomeOwner(val manifest: ModManifest, val spec: ModHomeSpec) {
    val page: ModPageLink? = spec.page?.let { ModPageLink(manifest.id, it) }
}

/** [known] 为 false 时模组列表还没读出来，这时画什么都可能马上要换掉 */
@Immutable
internal data class HomeTurn(val known: Boolean, val owner: HomeOwner? = null)

private val NobodysTurn = HomeTurn(known = true)

internal fun homeOwner(mods: List<InstalledMod>): HomeOwner? {
    val mod = ModHomes.owner(mods) ?: return null
    return mod.contributions.home?.let { HomeOwner(mod.manifest, it) }
}

/** 刚存了新版本，脚本还没来得及再说一遍要什么。关掉、收回权限和它自己说不要了都不算 */
internal fun isRestarting(mods: List<InstalledMod>, modId: String): Boolean = mods.any { mod ->
    mod.id == modId && mod.running && mod.isGranted(ModPermission.Home) && mod.contributions == ModContributions()
}

/** 只有重新开始的模组等它一小会儿，写模组时每存一次才不会闪一下。别的变化都是当场的，首页不能停在关掉的模组上 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun homeOwners(mods: Flow<List<InstalledMod>>, hold: Duration = RestartWait): Flow<HomeOwner?> = flow {
    var last: String? = null
    emitAll(
        mods.transformLatest { installed ->
            if (last?.let { isRestarting(installed, it) } == true) delay(hold)
            val owner = homeOwner(installed)
            last = owner?.manifest?.id
            emit(owner)
        }
    )
}.distinctUntilChanged()

/** 索引迟迟读不出来时先显示应用自己的首页 */
internal fun homeTurns(manager: ModManager): Flow<HomeTurn> = flow {
    withTimeoutOrNull(LoadWait) { manager.awaitLoaded() }
    emitAll(homeOwners(manager.mods).map { HomeTurn(known = true, it) })
}

/** 界面单独拿出来测试时没有模组，首页就是应用自己的 */
@Composable
internal fun rememberHomeTurn(): HomeTurn {
    val manager = LocalSongMenuMods.current?.manager ?: return NobodysTurn
    val turns = remember(manager) { homeTurns(manager) }
    val turn by turns.collectAsStateWithLifecycle(
        remember(manager) { if (manager.isLoaded) HomeTurn(known = true, homeOwner(manager.mods.value)) else HomeTurn(known = false) }
    )
    return turn
}

/** 模组的页面占着首页时，自带的部分全关了也要留着首页标签。列表还没读出来时不知道，返回 null */
@Composable
internal fun rememberHomeReplaced(): Boolean? = rememberHomeTurn().let { turn -> if (turn.known) turn.owner?.page != null else null }

private val RestartWait = 1.seconds
private val LoadWait = 800.milliseconds
