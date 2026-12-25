package moe.ouom.neriplayer.ui.viewmodel.podcast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.homeNeteaseFailureSection

private const val TAG = "HomePodcastFeed"

/** 首页横排里最多放几档，其余在“更多”页看 */
private const val HOME_PODCAST_LIMIT = 12

/** 首页播客的小模块，[sectionId] 是设置里排序和隐藏用的标识 */
enum class HomePodcastSource(val sectionId: String, val titleRes: Int) {
    RECOMMENDED(HomePodcastSubSectionIds.RECOMMENDED, CoreCommonR.string.podcast_recommended),
    HOT(HomePodcastSubSectionIds.HOT, CoreCommonR.string.podcast_hot);

    /** 从 [offset] 开始的一页。推荐只有一页 */
    internal suspend fun page(repository: NeteasePodcastRepository, offset: Int = 0): NeteasePodcastPage<NeteasePodcastRadio> = when (this) {
        RECOMMENDED -> NeteasePodcastPage(repository.recommended())
        HOT -> repository.hot(offset = offset)
    }
}

data class HomePodcastSectionState(
    val source: HomePodcastSource,
    val section: HomeSectionState<NeteasePodcastRadio> = HomeSectionState()
)

/**
 * 首页的播客。只取用户留着的小模块，卡片关掉以后一个请求也不发。
 *
 * [publish] 收到的就是要画的内容，已经按设置排好序，不包含该藏起来的。都在 [scope] 的线程上调用
 */
internal class HomePodcastFeed(
    private val scope: CoroutineScope,
    private val hasLogin: () -> Boolean,
    private val load: suspend (HomePodcastSource) -> List<NeteasePodcastRadio>,
    private val publish: (List<HomePodcastSectionState>) -> Unit
) {
    private val states = HashMap<HomePodcastSource, HomeSectionState<NeteasePodcastRadio>>()
    private val jobs = HashMap<HomePodcastSource, Job>()
    private var shown = emptyList<HomePodcastSource>()

    /** 首页开始取内容以后才能联网，离线和海外首页都不取 */
    private var active = false

    /** 设置里要显示哪些、按什么顺序 */
    fun show(sections: List<String>) {
        shown = sections.mapNotNull { id -> HomePodcastSource.entries.firstOrNull { it.sectionId == id } }
        (jobs.keys - shown.toSet()).forEach { source ->
            jobs.remove(source)?.cancel()
            states.remove(source)
        }
        if (active) shown.filterNot(states::containsKey).forEach(::fetch)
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
        states.entries.removeAll { it.value.loading && it.value.items.isEmpty() }
        states.replaceAll { _, state -> state.copy(loading = false) }
        publishShown()
    }

    private fun fetch(source: HomePodcastSource) {
        jobs[source]?.cancel()
        states[source] = HomeSectionState(items = states[source]?.items.orEmpty(), loading = true)
        jobs[source] = scope.launch {
            states[source] = runCatchingNonCancellation { load(source).distinctBy { it.id }.take(HOME_PODCAST_LIMIT) }
                .logFailure(TAG) { "load $source failed" }
                .fold({ HomeSectionState(items = it) }, { homeNeteaseFailureSection(it, hasLogin()) })
            publishShown()
        }
    }

    private fun publishShown() = publish(
        shown.mapNotNull { source -> states[source]?.takeUnless { it.hidden }?.let { HomePodcastSectionState(source, it) } }
    )
}
