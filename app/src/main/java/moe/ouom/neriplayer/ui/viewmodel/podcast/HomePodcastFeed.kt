package moe.ouom.neriplayer.ui.viewmodel.podcast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.homeNeteaseFailureSection

private const val TAG = "HomePodcastFeed"

/** 首页横排里最多放几档，其余在“更多”页看 */
private const val HOME_PODCAST_LIMIT = 12

/** 首页播客的一个小模块 */
sealed interface HomePodcastSectionState

/** 一排播客，点标题看完整列表 */
data class HomePodcastShelfState(
    val source: HomePodcastSource,
    val section: HomeSectionState<NeteasePodcastRadio> = HomeSectionState()
) : HomePodcastSectionState

/** 播客分区，每个都能点开。取不到时不占地方 */
data class HomePodcastCategoriesState(val categories: List<NeteasePodcastCategory>) : HomePodcastSectionState

/**
 * 首页的播客。只取用户留着的小模块，卡片关掉以后一个请求也不发。
 *
 * [publish] 收到的就是要画的内容，已经按设置排好序，不包含该藏起来的。都在 [scope] 的线程上调用
 */
internal class HomePodcastFeed(
    private val scope: CoroutineScope,
    private val hasLogin: () -> Boolean,
    private val load: suspend (HomePodcastSource) -> List<NeteasePodcastRadio>,
    private val loadCategories: suspend () -> List<NeteasePodcastCategory>,
    private val publish: (List<HomePodcastSectionState>) -> Unit
) {
    private val shelves = HashMap<HomePodcastSource, HomeSectionState<NeteasePodcastRadio>>()

    /** 还没取过时为 null */
    private var categories: List<NeteasePodcastCategory>? = null
    private val jobs = HashMap<String, Job>()
    private var shown = emptyList<String>()

    /** 首页开始取内容以后才能联网，离线和海外首页都不取 */
    private var active = false

    /** 设置里要显示哪些、按什么顺序 */
    fun show(sections: List<String>) {
        shown = sections.filter { it in HomePodcastSubSectionIds.DEFAULT_ORDER }
        (HomePodcastSubSectionIds.DEFAULT_ORDER - shown.toSet()).forEach(::forget)
        if (active) shown.filterNot(::isLoaded).forEach(::fetch)
        publishShown()
    }

    fun refresh() {
        active = true
        shown.forEach(::fetch)
        publishShown()
    }

    fun cancel() {
        active = false
        jobs.values.forEach(Job::cancel)
        jobs.clear()
        // 没取完的当作没取过，下次再取
        shelves.entries.removeAll { it.value.loading && it.value.items.isEmpty() }
        shelves.replaceAll { _, state -> state.copy(loading = false) }
        publishShown()
    }

    private fun isLoaded(id: String): Boolean = when (val source = homePodcastSourceOf(id)) {
        null -> categories != null
        else -> source in shelves
    }

    private fun forget(id: String) {
        jobs.remove(id)?.cancel()
        when (val source = homePodcastSourceOf(id)) {
            null -> categories = null
            else -> shelves.remove(source)
        }
    }

    private fun fetch(id: String) {
        jobs[id]?.cancel()
        val source = homePodcastSourceOf(id)
        if (source != null) shelves[source] = HomeSectionState(items = shelves[source]?.items.orEmpty(), loading = true)
        jobs[id] = scope.launch {
            if (source == null) fetchCategories() else fetchShelf(source)
            publishShown()
        }
    }

    private suspend fun fetchShelf(source: HomePodcastSource) {
        shelves[source] = runCatchingNonCancellation { load(source).distinctBy { it.id }.take(HOME_PODCAST_LIMIT) }
            .logFailure(TAG) { "load $source failed" }
            .fold({ HomeSectionState(items = it) }, { homeNeteaseFailureSection(it, hasLogin()) })
    }

    /** 分区很少变，刷新失败时留着原来的 */
    private suspend fun fetchCategories() {
        runCatchingNonCancellation { loadCategories().distinctBy { it.id } }
            .logFailure(TAG) { "load categories failed" }
            .onSuccess { categories = it }
    }

    private fun publishShown() = publish(
        shown.mapNotNull { id ->
            when (val source = homePodcastSourceOf(id)) {
                null -> categories?.ifEmpty { null }?.let(::HomePodcastCategoriesState)
                else -> shelves[source]?.takeUnless { it.hidden }?.let { HomePodcastShelfState(source, it) }
            }
        }
    )
}
