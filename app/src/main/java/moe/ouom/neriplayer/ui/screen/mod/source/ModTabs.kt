package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.home.mergeVisibleHomeSectionOrder
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.modIconVector

/** 模组标签存进顺序里的名字，后面跟着 [ModTab.id] */
internal const val MOD_TAB_PREFIX = "mod:"

/** 以前所有模组合成一个标签时用的名字。它一直留在顺序里，没排过的模组标签都放在它的位置 */
internal const val MOD_TAB_ANCHOR = "mods"

/** 洛雪脚本支持的平台不管来自几个脚本都是同一批，放在一个标签里 */
private const val LX_TAB = "neri.lx"

/** 够一个模组重新启动，又不至于让人以为页面卡住了 */
private const val MOD_START_WAIT_MILLIS = 5_000L

/** 探索页或媒体库里由模组占着的一个标签：一个音源、一个页面，或者洛雪脚本支持的全部平台 */
internal data class ModTab(val id: String, val name: String, val sources: List<ModSourceEntry>) {
    val key: String get() = MOD_TAB_PREFIX + id
}

/** 标签的先后跟着 [sources] 走 */
internal fun modTabs(sources: List<ModSourceEntry>): List<ModTab> =
    sources.groupBy { if (LxPlatform.ofSource(it.id) == null) it.id else LX_TAB }.map { (id, entries) ->
        ModTab(tabIdOf(id), entries.first().family, entries)
    }

/** 顺序是用逗号连起来存的，名字里不能有逗号 */
private fun tabIdOf(id: String) = id.replace(",", "%2C")

/** 顺序还没读出来时返回 null。没有模组时什么也不读 */
@Composable
internal fun rememberModTabs(vararg methods: String): List<ModTab>? {
    if (rememberModSources(*methods).isEmpty()) return emptyList()
    val sources = rememberOrderedModSources(*methods) ?: return null
    return remember(sources) { modTabs(sources) }
}

/**
 * 现在不在、但过一会儿会回来的标签：模组还没读出来，或者刚更新完、正在重新启动。
 * 用户停在那里时要等它，不能当成已经没有了，换到别的标签上。启动不起来的只等 [MOD_START_WAIT_MILLIS]
 */
@Composable
internal fun rememberReturningModTabs(): (String) -> Boolean {
    val manager = (LocalSongMenuMods.current ?: AppContainer.mods).manager
    val mods by manager.mods.collectAsStateWithLifecycle()
    val ready by produceState(manager.isLoaded, manager) {
        manager.awaitLoaded()
        value = true
    }
    val starting = remember(mods) { startingModTabs(mods) }
    var patient by remember(starting) { mutableStateOf(starting.isNotEmpty()) }
    LaunchedEffect(starting) {
        delay(MOD_START_WAIT_MILLIS)
        patient = false
    }
    return remember(starting, ready, patient) { { id -> !ready || patient && id.substringBefore('/') in starting } }
}

/** 开着、但启动以后还没有说自己有什么的模组，值是它们标签名字的开头 */
internal fun startingModTabs(mods: List<InstalledMod>): Set<String> =
    mods.filter { it.running && it.contributions == ModContributions() }
        .mapTo(HashSet()) { if (it.manifest.kind == ModKind.Lx) LX_TAB else tabIdOf(it.id) }

/** 一个标签里的来源，一定不是空的。标签已经不在了时返回 null */
@Composable
internal fun rememberModTab(id: String, vararg methods: String): List<ModSourceEntry>? = rememberModTabs(*methods)?.firstOrNull { it.id == id }?.sources

/** 标签上的名字。刚关掉的模组还没从标签栏移走时用笼统的说法 */
@Composable
internal fun modTabLabel(id: String, vararg methods: String): String =
    rememberModTabs(*methods)?.firstOrNull { it.id == id }?.name ?: stringResource(CoreCommonR.string.mod_source)

/** 标签名字前面的图标，模组没给就和内置的标签一样只有名字 */
@Composable
internal fun modTabIcon(id: String, vararg methods: String): ImageVector? {
    val icon = rememberModTab(id, *methods)?.first()?.icon
    return remember(icon) { icon?.let(::modIconVector) }
}

/**
 * 完整的标签顺序，由内置的 [defaults] 和模组的 [modTabs] 组成
 *
 * [saved] 是用户排过的。没排过的内置标签按默认顺序补在后面；没排过的模组标签放在 [MOD_TAB_ANCHOR] 的位置，
 * 更新以前排在那里的一个标签因此原地变成几个。[isKept] 说哪些暂时看不到的模组标签要留着位置
 */
internal fun tabOrder(
    saved: List<String>, defaults: List<String>, modTabs: List<String>, isKept: (String) -> Boolean = { false }
): List<String> {
    val placed = saved.filter { it in defaults || it in modTabs || isKept(it) }.distinct()
    val order = placed + (defaults - placed.toSet())
    val anchor = order.indexOf(MOD_TAB_ANCHOR).let { if (it < 0) order.size else it }
    return order.take(anchor) + (modTabs - placed.toSet()) + order.drop(anchor)
}

/** 把拖动后看得见的标签合并回完整的顺序，看不见的留在原位，卸载了的模组不再占位置 */
internal fun tabOrderAfterReorder(
    saved: List<String>, defaults: List<String>, reordered: List<String>, installed: Set<String>
): List<String> {
    val order = tabOrder(saved, defaults, reordered.filter { it.startsWith(MOD_TAB_PREFIX) }) { isTabOf(it, installed) }
    return mergeVisibleHomeSectionOrder(order, reordered)
}

/** 关着的模组也算装着，打开以后标签回到原来的位置 */
private fun isTabOf(key: String, installed: Set<String>): Boolean {
    if (!key.startsWith(MOD_TAB_PREFIX)) return false
    val owner = key.removePrefix(MOD_TAB_PREFIX).substringBefore('/')
    return owner == LX_TAB || owner in installed
}

internal fun installedMods(): Set<String> = AppContainer.mods.manager.mods.value.mapTo(HashSet()) { it.id }

/** 一个模组标签自己的滚动位置，还有选中的搜索种类和分类 */
@Stable
internal class ModTabState(index: Int = 0, offset: Int = 0, kind: String? = null, tag: String? = null) {
    val list = LazyListState(index, offset)
    var kind by mutableStateOf(kind)
    var tag by mutableStateOf(tag)

    /** 没选过时搜第一类。音源没说能搜哪几类就只搜歌 */
    fun kindOf(source: ModSourceEntry): ModListKind? = source.kinds.firstOrNull { it.id == kind } ?: source.kinds.firstOrNull()

    /** 模组更新以后没有了的分类不再算数 */
    fun tagOf(source: ModSourceEntry): String? = tag?.takeIf { chosen -> source.tags.any { it.id == chosen } }
}

/** 每个模组标签各记各的，来回切换时都在原来的地方 */
@Stable
internal class ModTabStates {
    private val states = LinkedHashMap<String, ModTabState>()

    fun of(tab: String): ModTabState = states.getOrPut(tab, ::ModTabState)

    companion object {
        private const val FIELDS = 5
        val Saver: Saver<ModTabStates, Any> = listSaver(
            save = { kept ->
                kept.states.flatMap { (tab, state) ->
                    listOf(tab, state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset, state.kind, state.tag)
                }
            },
            restore = { values: List<Any?> ->
                ModTabStates().apply {
                    values.chunked(FIELDS).forEach { (tab, index, offset, kind, tag) ->
                        states[tab as String] = ModTabState(index as Int, offset as Int, kind as String?, tag as String?)
                    }
                }
            }
        )
    }
}

@Composable
internal fun rememberModTabStates(): ModTabStates = rememberSaveable(saver = ModTabStates.Saver) { ModTabStates() }
