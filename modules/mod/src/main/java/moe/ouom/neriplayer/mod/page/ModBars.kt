package moe.ouom.neriplayer.mod.page

import moe.ouom.neriplayer.mod.manifest.ModBarButton
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 顶栏上的一个按钮，点了以后可能是某个模组的页面，也可能要问脚本 */
data class PlacedButton(val modId: String, val modName: String, val button: ModBarButton)

/** 应用自己的页面里的一块 */
data class PlacedCard(
    val modId: String, val modName: String, val id: String, val title: String?, val target: ModPageTarget, val modIcon: String = ""
)

/** 媒体库或者探索页里的一个标签。[forSource] 时它占着自己音源的那个标签，每处只有一个，多写的照常各占一个标签 */
data class PlacedTab(
    val modId: String, val id: String, val title: String, val icon: ModIcon?, val target: ModPageTarget, val forSource: Boolean = false
)

/**
 * 模组放在各处的入口，只读快照，不启动脚本
 *
 * 没在运行的模组和没给权限的都不算，所以关掉模组或者收回权限以后，这些入口当场就没了
 */
object ModBars {
    const val HOME = "home.top"
    const val LIBRARY = "library.top"
    const val EXPLORE = "explore.top"
    const val PLAYER = "player.top"
    const val LIBRARY_TAB = "library"
    const val EXPLORE_TAB = "explore"
    private const val MAX_PER_MOD = 4
    private const val MAX_CARDS_PER_MOD = 2
    private const val MAX_TITLE_CHARS = 40

    fun buttons(mods: List<InstalledMod>, place: String): List<PlacedButton> = allowed(mods).flatMap { mod ->
        mod.contributions.buttons.filter { it.place == place && (it.page == null || mod.isGranted(ModPermission.Page)) }.take(MAX_PER_MOD)
            .map { PlacedButton(mod.id, mod.manifest.name, it.copy(title = it.title.take(MAX_TITLE_CHARS))) }
    }

    fun tabs(mods: List<InstalledMod>, place: String): List<PlacedTab> = allowed(mods).flatMap { mod ->
        val pages = pages(mod).associateBy(ModPageSpec::id)
        val tabs = mod.contributions.tabs.filter { it.place == place }.take(MAX_PER_MOD).filter { it.page.page in pages }
        val own = if (mod.showsSource) tabs.firstOrNull { it.source } else null
        tabs.map { tab ->
            val page = pages.getValue(tab.page.page)
            PlacedTab(
                mod.id, tab.id, (tab.title ?: page.title).take(MAX_TITLE_CHARS), tab.icon ?: page.icon, tab.page, tab === own
            )
        }
    }

    /** [target] 这一页是不是占着自己音源的标签。同一处写了几个时，只有真的占着的那个算 */
    fun standsForSource(mod: InstalledMod, target: ModPageTarget): Boolean =
        listOf(LIBRARY_TAB, EXPLORE_TAB).any { place -> tabs(listOf(mod), place).any { it.forSource && it.target == target } }

    /** 详情页顶栏的位置，[kind] 是歌单、专辑还是歌手 */
    fun topOf(kind: String): String = "$kind.top"

    /** [place] 和标签一样写页面的名字：首页、媒体库、探索、播放页、设置，或者歌单、专辑和歌手 */
    fun cards(mods: List<InstalledMod>, place: String): List<PlacedCard> = allowed(mods).flatMap { mod ->
        val pages = pages(mod).mapTo(HashSet(), ModPageSpec::id)
        mod.contributions.cards.filter { it.place == place && it.page.page in pages }.take(MAX_CARDS_PER_MOD).map { card ->
            PlacedCard(mod.id, mod.manifest.name, card.id, card.title?.take(MAX_TITLE_CHARS), card.page, mod.manifest.icon)
        }
    }

    /** 能打开的页面 */
    fun pages(mod: InstalledMod): List<ModPageSpec> =
        if (mod.running && mod.isGranted(ModPermission.Page)) mod.contributions.pages else emptyList()

    /** 模组详情里列出来的页面，标了隐藏的不在里面 */
    fun listedPages(mod: InstalledMod): List<ModPageSpec> = pages(mod).filterNot(ModPageSpec::hidden)

    /** 写了却没有这一页的入口，它们不会出现。写进模组的日志，不然作者只能猜 */
    internal fun problems(declared: ModContributions): List<String> {
        val pages = declared.pages.mapTo(HashSet(), ModPageSpec::id)
        fun missing(what: String, target: ModPageTarget?): String? =
            target?.takeUnless { it.isNative || it.page in pages }?.let { "$what is not shown, there is no page \"${it.page}\"" }
        return declared.buttons.mapNotNull { missing("button ${it.id}", it.page) } + declared.tabs.mapNotNull { missing("tab ${it.id}", it.page) } +
            declared.tabs.filter { it.source && declared.source == null }.map { "tab ${it.id} is meant for the source, but this mod has no source" } +
            declared.cards.mapNotNull { missing("card ${it.id}", it.page) } + listOfNotNull(missing("the page for Home", declared.home?.page))
    }

    /** 音源没有权限时它的标签也不在，这时页面自己占一个标签 */
    private val InstalledMod.showsSource: Boolean get() = contributions.source != null && isGranted(ModPermission.Source)

    private fun allowed(mods: List<InstalledMod>) = mods.filter { it.running && it.isGranted(ModPermission.Bar) }
}
