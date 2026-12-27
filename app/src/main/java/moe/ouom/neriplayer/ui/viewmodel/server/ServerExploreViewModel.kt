package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbumDiscovery
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

private const val TAG = "ServerExploreViewModel"

internal data class ServerExploreSection(
    val profile: SubsonicProfile,
    val page: ServerBrowsePage = ServerBrowsePage(),
    val nextOffset: Int = 0,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: Int? = null,
    /** Whether the request in flight, or the one that just failed, asked for the next page. */
    val failedMore: Boolean = false
) {
    val hasContent: Boolean get() = page.songs.isNotEmpty() || page.albums.isNotEmpty() || page.artists.isNotEmpty()
    val loadingMore: Boolean get() = loading && failedMore
    /** Reloading over results that stay on screen; a first load shows its own placeholder instead. */
    val refreshing: Boolean get() = loading && !failedMore && hasContent
    val isEmptyResult: Boolean get() = loaded && !loading && error == null && !hasContent
}

internal data class ServerExploreState(
    val query: String = "",
    val category: ServerLibraryCategory = ServerLibraryCategory.SONGS,
    val discovery: ServerAlbumDiscovery = ServerAlbumDiscovery.NEWEST,
    val selectedProfileId: String? = null,
    val sections: List<ServerExploreSection> = emptyList(),
    val accountsLoading: Boolean = true,
    val accountsError: Int? = null,
    /** The tab is the one on screen. Requests are refused and cancelled while it is not. */
    val active: Boolean = false
)

/** Each server owns its offset and failure; a slow server cannot hold back completed results. */
internal class ServerExploreViewModel(
    private val repository: SubsonicRepository = AppContainer.subsonicRepository
) : ViewModel() {
    private val mutableState = MutableStateFlow(ServerExploreState())
    val state = mutableState.asStateFlow()
    private val requests = mutableMapOf<String, Job>()
    private val requestTokens = mutableMapOf<String, Long>()
    private val permits = Semaphore(3)
    private var generation = 0L
    private var token = 0L
    private val active: Boolean get() = state.value.active
    private var accountsJob: Job? = null

    init { reloadAccounts() }

    fun reloadAccounts() {
        accountsJob?.cancel()
        accountsJob = viewModelScope.launch {
            mutableState.update { it.copy(accountsLoading = true, accountsError = null) }
            try {
                repository.accounts.load()
                repository.accounts.profiles.collect { profiles ->
                    val enabled = profiles.filter { it.enabled }
                    val current = state.value
                    mutableState.update { it.copy(accountsLoading = false) }
                    if (enabled != current.sections.map { it.profile }) {
                        cancelRequests()
                        mutableState.update { it.copy(
                            sections = enabled.map(::ServerExploreSection),
                            selectedProfileId = it.selectedProfileId?.takeIf { id -> enabled.any { p -> p.id == id } }
                        ) }
                        loadVisible(debounce = state.value.query.isNotEmpty())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w(TAG, "Load music server accounts failed", error)
                mutableState.update { it.copy(accountsLoading = false, accountsError = CoreCommonR.string.server_error_load_accounts) }
            }
        }
    }

    fun setContext(query: String, active: Boolean) {
        val normalized = query.trim()
        val changed = state.value.query != normalized
        val activated = active && !this.active
        mutableState.update { it.copy(active = active) }
        if (!active) {
            cancelRequests()
            return
        }
        if (changed) {
            cancelRequests()
            mutableState.update { it.copy(query = normalized, sections = it.sections.map { section -> ServerExploreSection(section.profile) }) }
            loadVisible(debounce = normalized.isNotEmpty())
        } else if (activated) loadVisible()
    }

    fun setCategory(category: ServerLibraryCategory) {
        if (state.value.category == category) return
        mutableState.update { it.copy(category = category) }
        resetResults()
    }

    fun setDiscovery(discovery: ServerAlbumDiscovery) {
        if (state.value.discovery == discovery) return
        mutableState.update { it.copy(discovery = discovery) }
        resetResults()
    }

    fun selectProfile(id: String?) {
        if (id == state.value.selectedProfileId) return
        if (id != null && state.value.sections.none { it.profile.id == id }) return
        cancelRequests()
        mutableState.update { it.copy(selectedProfileId = id) }
        loadVisible()
    }

    fun refresh() {
        cancelRequests()
        loadVisible(force = true)
    }

    fun refresh(id: String) = load(id, force = true)

    /** Repeats what failed: without accounts there are no sections, so refreshing them would do nothing. */
    fun retry() = if (state.value.accountsError != null) reloadAccounts() else refresh()

    fun retry(id: String) {
        val section = state.value.sections.firstOrNull { it.profile.id == id } ?: return
        load(id, more = section.failedMore, force = true)
    }

    fun loadMore(id: String) = load(id, more = true)

    private fun resetResults() {
        cancelRequests()
        mutableState.update { it.copy(sections = it.sections.map { section -> ServerExploreSection(section.profile) }) }
        loadVisible()
    }

    private fun cancelRequests() {
        generation++
        requests.values.forEach(Job::cancel)
        requests.clear()
        requestTokens.clear()
        mutableState.update { it.copy(sections = it.sections.map { section -> section.copy(loading = false) }) }
    }

    private fun loadVisible(force: Boolean = false, debounce: Boolean = false) {
        val snapshot = state.value
        snapshot.sections.filter { snapshot.selectedProfileId == null || snapshot.selectedProfileId == it.profile.id }
            .filter { force || !it.loaded }
            .forEach { load(it.profile.id, force = force, debounce = debounce) }
    }

    private fun load(id: String, more: Boolean = false, force: Boolean = false, debounce: Boolean = false) {
        if (!active) return
        val snapshot = state.value
        val section = snapshot.sections.firstOrNull { it.profile.id == id } ?: return
        if (section.loading || (more && !section.page.hasMore)) return
        if (snapshot.selectedProfileId != null && snapshot.selectedProfileId != id) return
        val offset = if (more) section.nextOffset else 0
        val key = if (snapshot.query.isBlank()) {
            ServerBrowseKey(id, section.profile.revision, snapshot.discovery.cacheKind, offset = offset)
        } else ServerBrowseKey(id, section.profile.revision, snapshot.category.browseKind(snapshot.query), snapshot.query, offset)
        val version = generation
        val requestToken = ++token
        requestTokens[id] = requestToken
        updateSection(id) { it.copy(loading = true, error = null, failedMore = more) }
        requests[id] = viewModelScope.launch {
            try {
                if (debounce) delay(300)
                val page = permits.withPermit { repository.browse(key, force) }
                if (!isCurrent(id, version, requestToken)) return@launch
                NPLogger.d(TAG, "Server results loaded: profile=$id, kind=${key.kind}, offset=$offset, songs=${page.songs.size}, " +
                    "albums=${page.albums.size}, artists=${page.artists.size}, hasMore=${page.hasMore}")
                updateSection(id) { current ->
                    val previous = if (more) current.page else ServerBrowsePage()
                    val songs = (previous.songs + page.songs).distinctBy { it.stableKey() }
                    val albums = (previous.albums + page.albums).distinctBy { it.id }
                    val artists = (previous.artists + page.artists).distinctBy { it.id }
                    // A server that ignores the offset keeps returning full pages of rows already shown.
                    // Stop there, or a list that pages on scroll would request the same page forever.
                    val grew = songs.size + albums.size + artists.size >
                        previous.songs.size + previous.albums.size + previous.artists.size
                    current.copy(
                        page = page.copy(
                            songs = songs,
                            albums = albums,
                            artists = artists,
                            hasMore = page.hasMore && (!more || grew)
                        ),
                        nextOffset = offset + page.songs.size + page.albums.size + page.artists.size,
                        loaded = true, loading = false, error = null, failedMore = false
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w(TAG, "Server results failed: profile=$id, kind=${key.kind}, offset=$offset", error)
                if (isCurrent(id, version, requestToken)) updateSection(id) {
                    it.copy(loading = false, error = MusicServerViewModel.userError(error), failedMore = more)
                }
            }
        }
    }

    private fun isCurrent(id: String, version: Long, requestToken: Long): Boolean =
        active && generation == version && requestTokens[id] == requestToken

    private fun updateSection(id: String, transform: (ServerExploreSection) -> ServerExploreSection) {
        mutableState.update { it.copy(sections = it.sections.map { section ->
            if (section.profile.id == id) transform(section) else section
        }) }
    }
}
