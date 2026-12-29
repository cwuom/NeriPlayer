package moe.ouom.neriplayer.ui.viewmodel.podcast

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.policy.progress.resumeCompletionToleranceMs
import moe.ouom.neriplayer.core.player.policy.progress.resumeMinDurationMs
import moe.ouom.neriplayer.core.player.policy.progress.resumeMinPositionMs
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NETEASE_PODCAST_PROGRAM_PAGE_SIZE
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "PodcastDetailVM"

/** 读取播放历史记下的位置，默认接应用里的播放历史仓库 */
fun interface PodcastResumePositionSource {
    fun rememberedPosition(song: SongItem): Long

    /** 一次查一批单集的位置；默认逐首读取，接了播放历史的实现可以只建一次索引 */
    fun rememberedPositions(songs: List<SongItem>): Map<Long, Long> = buildMap {
        for (song in songs) {
            val position = rememberedPosition(song)
            if (position > 0L) put(song.id, position)
        }
    }

    /** 播放历史变化时发信号，让已经打开的详情页也能及时补上「上次听到」 */
    fun changes(): Flow<Unit> = emptyFlow()
    fun longFormProgressEnabled(): Boolean = true
}

private object AppPodcastResumePositionSource : PodcastResumePositionSource {
    override fun rememberedPosition(song: SongItem): Long =
        AppContainer.playHistoryRepo.rememberedPlaybackPosition(song)

    override fun rememberedPositions(songs: List<SongItem>): Map<Long, Long> =
        AppContainer.playHistoryRepo.rememberedPlaybackPositions(songs)

    override fun changes(): Flow<Unit> = combine(
        AppContainer.playHistoryRepo.historyFlow,
        AppContainer.settingsRepo.rememberLongFormPlaybackProgressFlow
    ) { _, _ -> Unit }

    override fun longFormProgressEnabled(): Boolean = PlayerManager.rememberLongFormPlaybackProgressEnabled
}

/** 与播放器使用同一套门槛：播客单集不限时长，未听完且听了一点就能续播 */
internal fun podcastResumablePosition(
    song: SongItem,
    rememberedMs: Long
): Long {
    val duration = song.durationMs.coerceAtLeast(0L)
    if (duration < song.resumeMinDurationMs()) return 0L
    val position = rememberedMs.coerceAtLeast(0L)
    val latest = duration - song.resumeCompletionToleranceMs()
    return position.takeIf { it >= song.resumeMinPositionMs() && it < latest } ?: 0L
}

data class PodcastDetailUiState(
    val radio: NeteasePodcastRadio,
    val subscribed: Boolean = false,
    /** 正在订阅或取消订阅，按钮先不能再点 */
    val changingSubscription: Boolean = false,
    val oldestFirst: Boolean = false
)

/** 一档播客的介绍、订阅状态和各期节目。[opened] 是列表里已经知道的部分，详情回来以后补全 */
class PodcastDetailViewModel(
    opened: NeteasePodcastRadio,
    private val repository: NeteasePodcastRepository = AppContainer.neteasePodcastRepo,
    private val readState: PodcastReadStateRepository = AppContainer.podcastReadState,
    private val resumePositionsSource: PodcastResumePositionSource = AppPodcastResumePositionSource,
    private val resumePositionsDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Long = SystemClock::elapsedRealtime
) : ViewModel() {
    private val radioId = opened.id
    private val detail = MutableStateFlow(PodcastDetailUiState(opened, opened.subscribed))
    private val mutableResumePositions = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val latestSongs = MutableStateFlow<List<SongItem>>(emptyList())
    private var resumeRefreshJob: Job? = null

    init {
        // 切歌或定时落盘改了播放历史时，不依赖页面重新进入就刷新标识
        viewModelScope.launch {
            resumePositionsSource.changes().collect { refreshResumePositions(latestSongs.value) }
        }
    }

    /** 单集上次听到的位置，用于列表里显示“上次听到 12:30” */
    val resumePositions: StateFlow<Map<Long, Long>> = mutableResumePositions.asStateFlow()

    /** 订阅列表取到了就以它为准，别处订阅或取消以后这里也跟着变 */
    val uiState: StateFlow<PodcastDetailUiState> = combine(detail, repository.subscriptions) { state, subscriptions ->
        if (subscriptions == null) state else state.copy(subscribed = subscriptions.any { it.id == radioId })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, detail.value)

    private val pages = PodcastPages<NeteasePodcastProgram>(viewModelScope, NETEASE_PODCAST_PROGRAM_PAGE_SIZE) { it.songId }
    val programs: StateFlow<PodcastListState<NeteasePodcastProgram>> = pages.state

    private var refreshedAt: Long? = null

    /** 上次取节目时订阅列表里写的期数 */
    private var refreshedCount = 0
    private var account = repository.account

    /** 订阅状态变过几次，换账号也算。比它早发出的详情请求晚回来时，里面的订阅状态已经过时 */
    private var subscriptionChanges = 0

    /** 每次打开这一页时调用。打开就算看过了更新 */
    fun enter(offlineMode: Boolean) {
        subscription()?.let { readState.markRead(listOf(it)) }
        pages.offline = offlineMode
        if (account != repository.account) {
            // 换了账号，之前的订阅状态不是这个账号的
            account = repository.account
            subscriptionChanges++
            refreshedAt = null
            detail.update { it.copy(subscribed = false) }
        }
        val fresh = refreshedAt?.let { now() - it < PODCAST_STALE_MS } == true
        if (!fresh || hasNewEpisodes()) refresh()
    }

    /** 一直开着的页面重新露出来时调用。只在有新的一期或换了账号时重新取，翻到后面的列表不会过一会儿就回到开头 */
    fun resume(offlineMode: Boolean) {
        if (hasNewEpisodes() || account != repository.account) enter(offlineMode)
    }

    private fun subscription(): NeteasePodcastRadio? = repository.subscriptions.value?.firstOrNull { it.id == radioId }

    /** 订阅列表里的期数比已经取到的多。这时列表标着有更新，没过期也要重新取，不然点进来看不到新的一期 */
    private fun hasNewEpisodes(): Boolean {
        val known = maxOf(refreshedCount, detail.value.radio.programCount)
        return (subscription()?.programCount ?: 0) > known
    }

    fun refresh() {
        if (pages.offline) return
        refreshedAt = now()
        refreshedCount = subscription()?.programCount ?: 0
        val changes = subscriptionChanges
        viewModelScope.launch {
            // 介绍取不到也不影响听节目
            runCatchingNonCancellation { repository.radio(radioId) }
                .logFailure(TAG) { "load podcast failed: id=$radioId" }
                .onSuccess { radio ->
                    val subscribed = if (changes == subscriptionChanges) radio.subscribed else detail.value.subscribed
                    detail.update { it.copy(radio = radio, subscribed = subscribed) }
                    if (uiState.value.subscribed || subscribed) readState.markRead(listOf(radio))
                }
        }
        openPrograms(keepItems = true)
    }

    /** 打开、翻页或从别的歌切回来时重新读一次，让列表标出哪一集还没听完 */
    fun refreshResumePositions(songs: List<SongItem>) {
        latestSongs.value = songs
        resumeRefreshJob?.cancel()
        if (!resumePositionsSource.longFormProgressEnabled() || songs.isEmpty()) {
            mutableResumePositions.value = emptyMap()
            return
        }
        // 建索引和算位置都放到后台，详情页滚动和列表回调不被大段播放历史拖住
        resumeRefreshJob = viewModelScope.launch(resumePositionsDispatcher) {
            val remembered = resumePositionsSource.rememberedPositions(songs)
            val positions = buildMap {
                for (song in songs) {
                    val position = podcastResumablePosition(song, remembered[song.id] ?: 0L)
                    if (position > 0L) put(song.id, position)
                }
            }
            ensureActive()
            mutableResumePositions.value = positions
        }
    }

    fun loadMore() = pages.loadMore()

    fun retry() = pages.retry()

    fun setOldestFirst(oldestFirst: Boolean) {
        if (pages.offline || detail.value.oldestFirst == oldestFirst) return
        detail.update { it.copy(oldestFirst = oldestFirst) }
        openPrograms(keepItems = false)
    }

    /** 没登录时由 [onSignedOut] 提示去登录，失败时 [onFailed] 说明原因，按钮回到原来的样子 */
    fun toggleSubscription(onSignedOut: () -> Unit, onFailed: (UiText) -> Unit) {
        if (!repository.signedIn) return onSignedOut()
        val state = uiState.value
        if (detail.value.changingSubscription) return
        val subscribe = !state.subscribed
        val requester = repository.account
        detail.update { it.copy(changingSubscription = true) }
        viewModelScope.launch {
            val result = runCatchingNonCancellation { repository.setSubscribed(state.radio, subscribe) }
                .logFailure(TAG) { "change subscription failed: id=$radioId" }
                .onSuccess { if (repository.account == requester) subscriptionChanged(state.radio, subscribe) }
            detail.update { it.copy(changingSubscription = false) }
            result.exceptionOrNull()?.let { onFailed(failureReason(it)) }
        }
    }

    /** 等结果时换了账号就不用调用，那是上一个账号的订阅 */
    private fun subscriptionChanged(radio: NeteasePodcastRadio, subscribed: Boolean) {
        subscriptionChanges++
        if (subscribed) readState.markRead(listOf(radio)) else readState.forget(radioId)
        detail.update { it.copy(subscribed = subscribed) }
    }

    private fun openPrograms(keepItems: Boolean) {
        val oldestFirst = detail.value.oldestFirst
        pages.open(keepItems) { offset -> repository.programs(radioId, offset, oldestFirst) }
    }
}
