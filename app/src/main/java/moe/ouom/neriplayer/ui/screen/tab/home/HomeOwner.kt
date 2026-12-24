package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModManifest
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

internal fun homeOwner(mods: List<InstalledMod>): HomeOwner? = ModHomes.owner(mods)?.let(::ownerOf)

private fun ownerOf(mod: InstalledMod): HomeOwner? = mod.contributions.home?.let { HomeOwner(mod.manifest, it) }

internal fun homeOwners(mods: Flow<List<InstalledMod>>): Flow<HomeOwner?> = ModHomes.owners(mods).map { it?.let(::ownerOf) }.distinctUntilChanged()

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

private val LoadWait = 800.milliseconds
