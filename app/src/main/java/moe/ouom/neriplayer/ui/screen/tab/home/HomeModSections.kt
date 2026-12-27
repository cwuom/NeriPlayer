package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.settings.home.homeOrderWithMods
import moe.ouom.neriplayer.data.model.settings.home.isModHomeKey
import moe.ouom.neriplayer.data.model.settings.home.modHomeKey
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModHome
import moe.ouom.neriplayer.mod.audio.ModHomeContent
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox
import moe.ouom.neriplayer.ui.component.song.playOrExplain
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.modIconVector
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardPlaces
import moe.ouom.neriplayer.ui.screen.mod.source.ModCoverRow
import moe.ouom.neriplayer.ui.screen.mod.source.ModOpener
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModOpener

/** 模组放在首页的一个分区。[owner] 是音源的名字，[key] 存进首页的顺序里 */
@Immutable
internal data class HomeModSection(val modId: String, val owner: String, val icon: ModIcon?, val content: ModExploreSection) {
    val key = modHomeKey(modId, content.id)
    val title: String get() = content.title.ifBlank { owner }
}

/** 先按模组的先后，再按模组自己写的先后 */
internal fun homeModSections(mods: List<InstalledMod>, answers: Map<String, ModHomeContent>): List<HomeModSection> =
    mods.filter(ModHome::hasHome).flatMap { mod ->
        val source = mod.contributions.source
        answers[mod.id]?.of(mod).orEmpty().map { HomeModSection(mod.id, source?.name ?: mod.manifest.name, source?.icon, it) }
    }

/** 用户藏起来的也在里面。没有模组往首页放东西时只看一眼模组列表 */
@Composable
internal fun rememberHomeModSections(mods: AppMods? = LocalSongMenuMods.current): List<HomeModSection> {
    if (mods == null) return emptyList()
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val sources = remember(installed) { installed.filter(ModHome::hasHome) }
    if (sources.isEmpty()) return emptyList()
    val home = mods.manager.home
    LaunchedEffect(home, sources.map { it.id }) { home.open() }
    val answers by home.sections.collectAsStateWithLifecycle()
    return remember(sources, answers) { homeModSections(sources, answers) }
}

@Composable
internal fun rememberHiddenHomeMods(): Set<String>? {
    val hidden by AppContainer.settingsRepo.sourceOrders.hiddenModHomeFlow.collectAsStateWithLifecycle(initialValue = null)
    return hidden
}

/** 首页要画的模组分区，[shown] 已经去掉了隐藏的 */
internal class HomeMods(
    shown: List<HomeModSection> = emptyList(), private val opener: ModOpener? = null,
    val active: Boolean = false, val refreshing: Boolean = false, val refresh: () -> Unit = {}
) {
    private val shown = shown.associateBy { it.key }
    val isEmpty: Boolean get() = shown.isEmpty()

    /** 把模组的分区放进 [saved] 记着的位置，内置的只留 [isShown] 说能显示的 */
    fun order(saved: List<String>, isShown: (String) -> Boolean = { true }): List<String> =
        homeOrderWithMods(saved, shown.keys.toList()).filter { isModHomeKey(it) || isShown(it) }

    /** 刷新按钮和下拉共用：先刷新 [native]，再取模组的 */
    fun refreshAfter(native: () -> Unit): () -> Unit = { native(); refresh() }

    /** [key] 是内置的分区时返回 false */
    fun add(grid: LazyGridScope, key: String, env: HomeMajorSectionEnv): Boolean {
        shown[key]?.let { grid.addHomeModBlock(it, opener, env) }
        return isModHomeKey(key)
    }
}

/** 首页现在该画的模组分区，不算藏起来的。离线时和其他推荐一样不显示，这时和没有模组往首页放东西时都返回 null */
@Composable
internal fun rememberShownHomeMods(offlineMode: Boolean, mods: AppMods): List<HomeModSection>? {
    val sections = rememberHomeModSections(mods)
    if (!keepHomeModsFresh(mods, offlineMode) || offlineMode) return null
    val hidden = rememberHiddenHomeMods()
    return remember(sections, hidden) { if (hidden == null) emptyList() else sections.filterNot { it.key in hidden } }
}

@Composable
internal fun rememberHomeMods(offlineMode: Boolean, mods: AppMods? = LocalSongMenuMods.current): HomeMods {
    if (mods == null) return NoHomeMods
    val shown = rememberShownHomeMods(offlineMode, mods) ?: return NoHomeMods
    val home = mods.manager.home
    val loading by home.loading.collectAsStateWithLifecycle()
    val opener = rememberModOpener(mods)
    val scope = rememberCoroutineScope()
    return remember(shown, loading, opener) {
        HomeMods(shown, opener, active = true, refreshing = loading > 0) { scope.launch { home.refresh(force = true) } }
    }
}

private val NoHomeMods = HomeMods()

/** 装了新的、换了版本或者换了账号时取一次首页的内容，不久前刚取过的不再取。没有模组往首页放东西时返回 false */
@Composable
private fun keepHomeModsFresh(mods: AppMods, offline: Boolean): Boolean {
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val visits = remember(installed) { installed.filter(ModHome::hasHome).map { it.id to it.contentOwner } }
    if (visits.isEmpty()) return false
    val home = mods.manager.home
    LaunchedEffect(home, visits, offline) {
        home.open()
        if (!offline) home.refresh(force = false)
    }
    return true
}

private fun LazyGridScope.addHomeModBlock(section: HomeModSection, opener: ModOpener?, env: HomeMajorSectionEnv) {
    homeItem(env.registerKey("${section.key}:header"), { GridItemSpan(maxLineSpan) }, HomeContentTypeHeader) {
        val icon = remember(section.icon) { section.icon?.let(::modIconVector) } ?: Icons.Outlined.Extension
        SectionHeader(icon, section.title, if (section.content.more) ({ opener?.section(section.modId, section.content) }) else null)
    }
    val songs = section.content.songs
    homeItem(
        env.registerKey("${section.key}:content"), { GridItemSpan(maxLineSpan) },
        if (songs.isEmpty()) HomeContentTypeModCovers else HomeContentTypeSongPager
    ) {
        if (songs.isEmpty()) opener?.let { ModCoverRow(section.content.items, env.offlineMode, it, inset = 0.dp) }
        else ResponsiveSongPagerList(
            songs, { list, index -> playOrExplain(list, index, play = env.onSongClick) }, env.favoriteSongLookup, env.downloadPresenceVersion,
            env.onFavoriteToggle, env.onShowSnackbar, env.offlineMode
        )
    }
}

private const val HomeContentTypeModCovers = "home:mod:covers"
private const val LOAD_WAIT_MILLIS = 2_000L

/** 内置的分区全藏起来时，首页还有没有模组的分区或者卡片。模组列表还没读出来时返回 null，最多等一小会儿 */
@Composable
private fun rememberHomeKeptByMods(offline: Boolean, mods: AppMods? = LocalSongMenuMods.current): Boolean? {
    if (mods == null) return false
    // 首页标签不在的时候只有这里会去问。刚装的模组还没有存下的内容，不问就永远不知道它有
    keepHomeModsFresh(mods, offline)
    val kept by produceState<Boolean?>(null, mods) {
        val manager = mods.manager
        withTimeoutOrNull(LOAD_WAIT_MILLIS) { manager.awaitLoaded() }
        if (manager.mods.value.any(ModHome::hasHome)) manager.home.open()
        combine(manager.mods, manager.home.sections, AppContainer.settingsRepo.sourceOrders.hiddenModHomeFlow) { installed, answers, hidden ->
            ModBars.cards(installed, ModCardPlaces.HOME).isNotEmpty() || homeModSections(installed, answers).any { it.key !in hidden }
        }.collect { value = it }
    }
    return kept
}

/** 自带的部分全关了，但是模组还占着首页或者往里面放了东西时，也要留着首页标签。还不知道时返回 null */
@Composable
internal fun rememberHomeHeldByMods(offline: Boolean = rememberOfflineModeState().value): Boolean? {
    val held = listOf(rememberHomeReplaced(), rememberHomeKeptByMods(offline))
    return if (true in held) true else false.takeIf { null !in held }
}

/** 有模组的分区时首页也能下拉刷新。标题栏还没展开完时，下拉要先把它展开 */
@Composable
internal fun HomeRefreshBox(
    mods: HomeMods, onRefresh: () -> Unit, atTop: () -> Boolean, modifier: Modifier, content: @Composable BoxScope.() -> Unit
) {
    var pulled by remember { mutableStateOf(false) }
    if (pulled) LaunchedEffect(mods.refreshing) { if (!mods.refreshing) { delay(PULL_START_MILLIS); pulled = false } }
    val expanded by remember { derivedStateOf(atTop) }
    PullToRefreshBox(
        isRefreshing = pulled,
        onRefresh = { pulled = true; onRefresh() },
        modifier = modifier,
        enabled = mods.active && expanded,
        content = content
    )
}

/** 松手到真的开始取之间的一小段时间，这期间不能当作已经取完 */
private const val PULL_START_MILLIS = 300L
