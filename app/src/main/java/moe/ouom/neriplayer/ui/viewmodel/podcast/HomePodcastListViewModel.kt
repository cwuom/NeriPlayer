package moe.ouom.neriplayer.ui.viewmodel.podcast

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NETEASE_PODCAST_RADIO_PAGE_SIZE
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository

/** 首页一排播客的完整列表，或者一个分区。从一档播客里退回来时，翻到的几页还在 */
class HomePodcastListViewModel(
    private val source: PodcastListSource,
    private val repository: NeteasePodcastRepository = AppContainer.neteasePodcastRepo,
    private val now: () -> Long = SystemClock::elapsedRealtime
) : ViewModel() {
    private val pages = PodcastPages<NeteasePodcastRadio>(viewModelScope, NETEASE_PODCAST_RADIO_PAGE_SIZE) { it.id }
    val radios: StateFlow<PodcastListState<NeteasePodcastRadio>> = pages.state

    private var refreshedAt: Long? = null

    /** 每次打开这一页时调用 */
    fun enter(offlineMode: Boolean) {
        pages.offline = offlineMode
        if (refreshedAt?.let { now() - it < PODCAST_STALE_MS } != true) refresh()
    }

    fun refresh() {
        if (pages.offline) return
        refreshedAt = now()
        pages.open(keepItems = true) { offset -> source.page(repository, offset) }
    }

    fun loadMore() = pages.loadMore()

    fun retry() = pages.retry()
}
