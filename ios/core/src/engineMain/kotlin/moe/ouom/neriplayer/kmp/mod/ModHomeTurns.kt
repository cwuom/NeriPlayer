package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.page.ModHomes
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 首页的一块。用户关掉的也算，[isVisible] 是 false */
data class HomeFact(val id: String, val title: String, val isVisible: Boolean)

/** 想要首页也得到了许可的一个模组。[page] 不为空时整个换成它的页面，为空时只排一排应用自己的首页 */
@ConsistentCopyVisibility
data class ModHomeClaim internal constructor(
    val modId: String, val modName: String, val summary: String, val look: ModLook, val page: ModPageLink?, internal val spec: ModHomeSpec
) {
    /**
     * 按模组说的排一排 [visible]，再藏起它不要的。[visible] 是用户自己开着的，按现在的先后
     *
     * 安卓首页的一个部分在这里分成好几块，模组写安卓的编号也管用
     */
    fun arrange(visible: List<String>): List<String> = ModHomes.arrange(visible, spec.here())
}

/** [owner] 是首页现在归谁，[asking] 是用户能从里面选的 */
data class ModHomeTurn(val owner: ModHomeClaim?, val asking: List<ModHomeClaim>)

/** 谁来管首页。规则和用户的选择都和安卓一样 */
class ModHomeTurns internal constructor(private val manager: ModManager, private val ui: CoroutineScope) {
    fun observe(onChange: (ModHomeTurn) -> Unit): Subscription = Subscription(ui.launch {
        manager.awaitLoaded()
        combine(ModHomes.owners(manager.mods), manager.mods) { owner, mods -> ModHomeTurn(owner?.claim(), ModHomes.asking(mods).mapNotNull { it.claim() }) }
            .distinctUntilChanged().collect { onChange(it) }
    })

    /** 用户选了 [modId]，为空时把首页要回来 */
    fun choose(modId: String?) = manager.homeDesk.choose(modId)

    /** 模组想把开着的全藏起来时不听它的，在它的日志里说明原因 */
    fun check(claim: ModHomeClaim, visible: List<String>) = manager.homeDesk.checkHidden(claim.modId, visible, claim.spec.here())

    private fun InstalledMod.claim(): ModHomeClaim? = contributions.home?.let { home ->
        ModHomeClaim(id, manifest.name, manifest.description, manifest.look(), home.page?.let { ModPageLink(id, it) }, home)
    }
}

private fun ModHomeSpec.here() = copy(order = order.flatMap(::blocksOf), hidden = hidden.flatMap(::blocksOf))

private fun blocksOf(id: String): List<String> = AndroidSections[id] ?: listOf(id)

private val AndroidSections = mapOf(
    "continue" to listOf("opened", "recent"),
    "radar" to listOf("PRIVATE_RADAR", "RADAR_PLAYLISTS", "roaming"),
    "trending" to listOf("SOARING_SONGS", "HOT_SONGS", "NEW_SONGS", "CHARTS"),
    "recommended" to listOf(
        "DAILY_SONGS", "DAILY_PLAYLISTS", "RECOMMENDED_PLAYLISTS", "SELECTED_PLAYLISTS", "LATEST_SONGS", "LATEST_ALBUMS", "HOT_ARTISTS"
    ),
    "bilibili" to listOf("BILI_HOT", "BILI_CHARTS"),
    "spotlight" to listOf("YOUTUBE_PICKS"),
    "feed" to listOf("YOUTUBE_PICKS")
)
