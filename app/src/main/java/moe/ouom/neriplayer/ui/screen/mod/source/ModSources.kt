package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.model.settings.home.mergeVisibleHomeSectionOrder
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSourceTag
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.common.saveTabOrder
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 打开歌单详情。探索页和媒体库的外层各自提供，返回时回到原来的位置；别处为空，歌单就单独开一页 */
internal val LocalModPlaylistOpener = staticCompositionLocalOf<((ModPlaylist) -> Unit)?> { null }

/**
 * 一个能浏览的来源：模组自己的音源，洛雪脚本支持的某个平台，或者模组放在这里的一个页面
 *
 * [family] 是几个平台共同的名字，[page] 不为空时内容由那个页面来画。[owner] 变了说明模组换了一份或者换了账号，原来取到的内容要重新取。
 * [places] 是音源用自己的页面代替的那几处，标签还是音源的，位置、登录提示和新建歌单都不变
 */
internal data class ModSourceEntry(
    val id: String, val name: String, private val methods: Set<String>, val account: String? = null, val family: String = name,
    val login: ModSourceLogin = ModSourceLogin.NotNeeded, val page: ModPageLink? = null, val icon: ModIcon? = null,
    val kinds: List<ModListKind> = emptyList(), val tags: List<ModSourceTag> = emptyList(), val owner: String = "",
    private val places: Map<String, ModPageLink> = emptyMap()
) {
    /** [place] 是媒体库还是探索页。返回 null 时由应用来画 */
    fun pageAt(place: String): ModPageLink? = page ?: places[place]

    /** 模组的页面放在那里时，也算能做这件事 */
    fun supports(vararg any: String): Boolean = any.any { it in methods || it in places.keys.map(PLACE_METHODS::get) }

    /** 应用自己能向音源要到内容。只有模组页面的不算，不画模组页面的界面用它来判断 */
    fun answers(method: String): Boolean = page == null && method in methods
}

/** 这个音源现在需不需要用户去登录 */
internal enum class ModSourceLogin { NotNeeded, Missing, Expired }

private fun loginOf(mod: InstalledMod): ModSourceLogin = when {
    mod.contributions.source?.login == null || !mod.isGranted(ModPermission.Account) -> ModSourceLogin.NotNeeded
    mod.accountName == null -> ModSourceLogin.Missing
    mod.accountExpired -> ModSourceLogin.Expired
    else -> ModSourceLogin.NotNeeded
}

/** 来源列表里需要翻译的名字 */
internal class LxSourceNames(val family: String, val platforms: Map<LxPlatform, String>)

internal fun modSources(mods: List<InstalledMod>, names: LxSourceNames): List<ModSourceEntry> {
    val usable = mods.filter { it.running && it.isGranted(ModPermission.Source) }
    return usable.mapNotNull { mod ->
        mod.contributions.source?.let {
            val places = placesOf(mod)
            ModSourceEntry(
                mod.id, it.name, it.methods.toSet(), mod.accountName, login = loginOf(mod), icon = it.icon,
                // 脚本把同一个写了两遍时只留一个，列表按编号认，重复了会出错
                kinds = it.kinds.distinctBy(ModListKind::id), tags = it.tags.distinctBy(ModSourceTag::id), owner = mod.contentOwner, places = places
            )
        }
    } + lxSources(usable.filter { it.contributions.lxSources.isNotEmpty() }, names)
}

private fun placesOf(mod: InstalledMod): Map<String, ModPageLink> = PLACE_METHODS.keys.mapNotNull { place ->
    ModBars.tabs(listOf(mod), place).firstOrNull { it.forSource }?.let { place to ModPageLink(it.modId, it.target) }
}.toMap()

/** 模组放在媒体库或者探索页里的页面，与音源排在一起，一样能拖动换位置 */
internal fun modPageTabs(mods: List<InstalledMod>): List<ModSourceEntry> = PLACE_METHODS.flatMap { (place, method) -> tabsAt(mods, place, method) }

private fun tabsAt(mods: List<InstalledMod>, place: String, method: String) = ModBars.tabs(mods, place).filterNot { it.forSource }.map { tab ->
    ModSourceEntry(tabId(tab.modId, place, tab.id), tab.title, setOf(method), page = ModPageLink(tab.modId, tab.target), icon = tab.icon)
}

private fun tabId(modId: String, place: String, id: String) = "$modId/$place/$id"

/** 用户排的顺序里能有哪些来源。停用的、收回了权限的也算，重新打开时才会回到原来的位置 */
internal fun orderableSources(mods: List<InstalledMod>): List<String> = mods.map { it.id } + LxPlatform.entries.map { it.sourceId } +
    mods.flatMap { mod -> mod.contributions.tabs.map { tabId(mod.id, it.place, it.id) } }

/** 洛雪脚本自己不会搜索，歌由应用来搜，所以按脚本支持的平台列出来 */
private fun lxSources(scripts: List<InstalledMod>, names: LxSourceNames): List<ModSourceEntry> {
    val family = scripts.singleOrNull()?.manifest?.name ?: names.family
    return LxPlatform.entries.filter { platform -> scripts.any { platform.id in it.contributions.lxSources } }
        .map { ModSourceEntry(it.sourceId, names.platforms.getValue(it), setOf(SEARCH_METHOD), family = family) }
}

@Composable
private fun lxSourceNames() = LxSourceNames(
    family = stringResource(CoreCommonR.string.mod_kind_lx),
    platforms = mapOf(
        LxPlatform.QQMusic to stringResource(CoreCommonR.string.lyrics_match_source_qq_music),
        LxPlatform.Kugou to stringResource(CoreCommonR.string.lyrics_match_source_kugou),
        LxPlatform.NetEase to stringResource(CoreCommonR.string.lyrics_match_source_cloud_music)
    )
)

/** 平时就是应用的那一份，测试里可以换掉 */
internal val shownMods: AppMods
    @Composable @ReadOnlyComposable
    get() = LocalSongMenuMods.current ?: AppContainer.mods

/** 模组还没读出来时返回 null */
@Composable
internal fun rememberModSources(vararg methods: String): List<ModSourceEntry>? {
    val installed by shownMods.manager.steadyMods.collectAsStateWithLifecycle()
    val names = lxSourceNames()
    return remember(installed, names.family) {
        installed?.let { mods -> (modSources(mods, names) + modPageTabs(mods)).filter { it.supports(*methods) } }
    }
}

/** 上次读到的顺序，再次进入页面时先用它，模组的标签从第一帧就在 */
@Volatile
private var lastModSourceOrder: List<String>? = null

/** 按用户排的顺序。还没读出来时返回 null，免得先打开一个排在后面的来源 */
@Composable
internal fun rememberOrderedModSources(vararg methods: String): List<ModSourceEntry>? {
    val sources = rememberModSources(*methods)
    val saved = AppContainer.settingsRepo.sourceOrders
    val order by remember(saved) { saved.modSourceOrderFlow.onEach { lastModSourceOrder = it } }
        .collectAsStateWithLifecycle(initialValue = remember { lastModSourceOrder })
    return remember(sources, order) { order?.let { saved -> sources?.let { modSourcesInOrder(it, saved) } } }
}

/** 用户排过的在前面，后来安装的接在末尾 */
internal fun modSourcesInOrder(sources: List<ModSourceEntry>, order: List<String>): List<ModSourceEntry> =
    sources.sortedBy { source -> order.indexOf(source.id).takeIf { it >= 0 } ?: order.size }

/** 把拖动后的顺序合并回完整顺序：[visible] 之外的音源（停用的、这一页用不到的）留在原位，卸载了的去掉 */
internal fun modSourceOrderAfterReorder(installed: List<String>, order: List<String>, visible: List<String>): List<String> {
    val known = order.filter(installed::contains)
    return mergeVisibleHomeSectionOrder(known + (installed - known.toSet()), visible)
}

internal suspend fun saveModSourceOrder(visible: List<String>): Boolean = saveTabOrder("ModSourceOrder") {
    val installed = orderableSources(AppContainer.mods.manager.mods.value)
    val order = AppContainer.settingsRepo.sourceOrders.modSourceOrderFlow.first()
    AppContainer.settingsRepo.sourceOrders.setModSourceOrder(modSourceOrderAfterReorder(installed, order, visible))
}

private const val SEARCH_METHOD = "search"
private const val EXPLORE_METHOD = "explore"
internal val ModExploreMethods = arrayOf(SEARCH_METHOD, EXPLORE_METHOD)
private const val PLAYLISTS_METHOD = "playlists"

/** 页面放在那里时，当成能做这件事的音源来对待 */
private val PLACE_METHODS = mapOf(ModBars.LIBRARY_TAB to PLAYLISTS_METHOD, ModBars.EXPLORE_TAB to EXPLORE_METHOD)

/** 有其中一个就在媒体库里占一个标签 */
internal val ModLibraryMethods = arrayOf(PLAYLISTS_METHOD, "savedAlbums", "savedArtists", "radio")
