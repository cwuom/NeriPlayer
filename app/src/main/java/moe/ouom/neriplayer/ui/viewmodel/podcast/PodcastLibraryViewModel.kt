package moe.ouom.neriplayer.ui.viewmodel.podcast

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.local.podcast.podcastUnreadCounts
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "PodcastLibraryVM"

/** 再次打开媒体库时，订阅列表比这更旧就重新取，更新提示才不会一直停在很久以前 */
private const val SUBSCRIPTIONS_STALE_MS = 30 * 60 * 1000L

data class PodcastLibraryUiState(
    val signedIn: Boolean = false,
    /** 还没取到时为 null */
    val subscriptions: List<NeteasePodcastRadio>? = null,
    /** 播客编号对应没看过的期数，没有更新的不在里面 */
    val unread: Map<Long, Int> = emptyMap(),
    val refreshing: Boolean = false,
    val error: UiText? = null
)

/** 媒体库里订阅的播客。登录状态变了会自己重新取，离线时不发请求 */
class PodcastLibraryViewModel(
    private val repository: NeteasePodcastRepository = AppContainer.neteasePodcastRepo,
    private val readState: PodcastReadStateRepository = AppContainer.podcastReadState,
    accounts: Flow<String?> = neteaseAccounts(),
    private val now: () -> Long = SystemClock::elapsedRealtime
) : ViewModel() {
    private data class Loading(val signedIn: Boolean = false, val refreshing: Boolean = false, val error: UiText? = null)

    private val loading = MutableStateFlow(Loading(signedIn = repository.signedIn))
    private val offline = MutableStateFlow<Boolean?>(null)
    private var refreshJob: Job? = null
    private var refreshedAt = 0L

    val uiState: StateFlow<PodcastLibraryUiState> =
        combine(repository.subscriptions, readState.seen, loading) { subscriptions, seen, loading ->
            val unread = podcastUnreadCounts(subscriptions.orEmpty(), seen)
            PodcastLibraryUiState(loading.signedIn, subscriptions, unread, loading.refreshing, loading.error)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, PodcastLibraryUiState(signedIn = repository.signedIn))

    init {
        viewModelScope.launch {
            combine(accounts.distinctUntilChanged(), offline.filterNotNull(), ::Pair).collect { (account, offline) ->
                refreshJob?.cancel()
                repository.forgetOtherAccount()
                loading.value = Loading(signedIn = account != null)
                if (account != null && !offline) refresh()
            }
        }
    }

    /** 打开媒体库时调用 */
    fun enter(offlineMode: Boolean) {
        val entered = offline.value == offlineMode
        offline.value = offlineMode
        if (entered && now() - refreshedAt > SUBSCRIPTIONS_STALE_MS) refresh()
    }

    fun refresh() {
        if (!loading.value.signedIn || offline.value != false || refreshJob?.isActive == true) return
        loading.update { it.copy(refreshing = true, error = null) }
        refreshJob = viewModelScope.launch {
            val result = runCatchingNonCancellation {
                repository.refreshSubscriptions()
                repository.subscriptions.value?.let(readState::sync)
            }.logFailure(TAG) { "load subscriptions failed" }
            refreshedAt = now()
            loading.update { it.copy(refreshing = false, error = result.exceptionOrNull()?.let(::failureReason)) }
        }
    }

    fun markAllRead() = readState.markRead(repository.subscriptions.value.orEmpty())
}

/** 登录的网易云账号，没登录时为 null。客户端已经用上新的登录信息以后才发出 */
private fun neteaseAccounts(): Flow<String?> = flow { emitAll(AppContainer.neteaseCookieRepo.cookieFlow) }
    .map { cookies ->
        AppContainer.neteaseCookieRepo.withCurrentCookiesIfMatches(cookies) { AppContainer.neteaseClient.setPersistedCookies(it) }
        cookies["MUSIC_U"]?.ifBlank { null }
    }
    .flowOn(Dispatchers.IO)
