package moe.ouom.neriplayer.ui.viewmodel.artist

import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.i18n.failureReason
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSection
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.concurrent.RequestGeneration
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient

private const val TAG = "NERI-YTCreatorItems"

data class YouTubeMusicCreatorItemsUiState(
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val error: UiText? = null,
    val loadMoreError: UiText? = null,
    val title: String = "",
    val items: List<YouTubeMusicCreatorItem> = emptyList(),
    val continuation: String? = null,
    val playbackQueueLoading: Boolean = false,
    val playbackQueueError: UiText? = null
)

class YouTubeMusicCreatorItemsViewModel internal constructor(
    application: Application,
    private val client: YouTubeMusicClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, AppContainer.youtubeMusicClient)
    private val _uiState = MutableStateFlow(YouTubeMusicCreatorItemsUiState())
    val uiState: StateFlow<YouTubeMusicCreatorItemsUiState> = _uiState
    private val _playbackRequests = MutableSharedFlow<YouTubeMusicCreatorPlaybackQueue>()
    internal val playbackRequests: SharedFlow<YouTubeMusicCreatorPlaybackQueue> =
        _playbackRequests.asSharedFlow()

    private var currentSection: YouTubeMusicCreatorSection? = null
    private var currentSectionKey: String? = null
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var playbackQueueJob: Job? = null
    private val requests = RequestGeneration()

    fun start(section: YouTubeMusicCreatorSection, forceRefresh: Boolean = false) {
        val endpoint = section.moreEndpoint ?: return
        val sectionKey = creatorSectionKey(section)
        if (!forceRefresh && sectionKey == currentSectionKey && _uiState.value.items.isNotEmpty()) {
            return
        }
        val previous = _uiState.value.takeIf { sectionKey == currentSectionKey }
        val request = requests.advance()
        currentSection = section
        currentSectionKey = sectionKey
        loadJob?.cancel()
        loadMoreJob?.cancel()
        playbackQueueJob?.cancel()
        _uiState.value = YouTubeMusicCreatorItemsUiState(
            loading = true,
            title = previous?.title?.ifBlank { section.title } ?: section.title,
            items = previous?.items.orEmpty(),
            continuation = previous?.continuation
        )
        loadJob = viewModelScope.launch {
            try {
                val page = withContext(ioDispatcher) {
                    client.getCreatorItems(endpoint = endpoint, fallbackTitle = section.title)
                }
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                _uiState.update { current ->
                    current.copy(
                        loading = false,
                        error = null,
                        title = page.title.ifBlank { section.title },
                        items = page.items.distinctBy(::creatorItemKey),
                        continuation = page.continuation
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                NPLogger.e(TAG, "load creator items failed: title=${section.title}", error)
                _uiState.update { current ->
                    current.copy(
                        loading = false,
                        error = creatorItemsError(section.title, error)
                    )
                }
            }
        }
    }

    fun retry() {
        currentSection?.let { start(it, forceRefresh = true) }
    }

    fun loadMore() {
        val section = currentSection ?: return
        val continuation = _uiState.value.continuation ?: return
        if (
            _uiState.value.loading ||
            _uiState.value.loadingMore ||
            playbackQueueJob?.isActive == true
        ) {
            return
        }
        val sectionKey = currentSectionKey ?: return
        val request = requests.capture()
        _uiState.update { it.copy(loadingMore = true, loadMoreError = null) }
        loadMoreJob = viewModelScope.launch {
            try {
                val page = withContext(ioDispatcher) {
                    client.getCreatorItemsContinuation(continuation)
                }
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                _uiState.update { current ->
                    val merged = (current.items + page.items).distinctBy(::creatorItemKey)
                    current.copy(
                        loadingMore = false,
                        title = current.title.ifBlank { page.title.ifBlank { section.title } },
                        items = merged,
                        continuation = page.continuation.takeUnless {
                            it == continuation && merged.size == current.items.size
                        }
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                NPLogger.e(TAG, "load more creator items failed: title=${section.title}", error)
                _uiState.update {
                    it.copy(
                        loadingMore = false,
                        loadMoreError = creatorItemsError(section.title, error)
                    )
                }
            }
        }
    }

    fun playSong(item: YouTubeMusicCreatorItem) {
        val section = currentSection ?: return
        val sectionKey = currentSectionKey ?: return
        if (
            item.videoId.isBlank() ||
            _uiState.value.loadingMore ||
            playbackQueueJob?.isActive == true
        ) {
            return
        }
        val request = requests.capture()
        val playbackSection = section.copy(items = _uiState.value.items)
        playbackQueueJob = viewModelScope.launch {
            _uiState.update { current ->
                current.copy(playbackQueueLoading = true, playbackQueueError = null)
            }
            try {
                val queue = withContext(ioDispatcher) {
                    loadYouTubeMusicCreatorPlaybackQueue(
                        section = playbackSection,
                        selectedItem = item,
                        fetchFirstPage = client::getCreatorItems,
                        fetchContinuation = client::getCreatorItemsContinuation
                    )
                } ?: throw IllegalStateException("No playable YouTube Music items")
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                _playbackRequests.emit(queue)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrentRequest(sectionKey, request)) {
                    return@launch
                }
                NPLogger.e(TAG, "load creator playback queue failed: title=${section.title}", error)
                _uiState.update {
                    it.copy(playbackQueueError = creatorItemsError(section.title, error))
                }
            } finally {
                if (isCurrentRequest(sectionKey, request)) {
                    _uiState.update { it.copy(playbackQueueLoading = false) }
                }
            }
        }
    }

    private fun isCurrentRequest(sectionKey: String, request: RequestGeneration.Ticket): Boolean =
        request.isCurrent && sectionKey == currentSection?.let(::creatorSectionKey)

    private fun creatorItemsError(sectionTitle: String, error: Exception): UiText {
        return feedbackText(
            CoreCommonR.string.youtube_creator_items_load_failed,
            sectionTitle,
            failureReason(error)
        )
    }
}

private fun creatorSectionKey(section: YouTubeMusicCreatorSection): String {
    return "${youtubeMusicCreatorSectionKey(section)}:${YouTubeContentSettings.catalogKey()}"
}

private fun creatorItemKey(item: YouTubeMusicCreatorItem): String {
    return youtubeMusicCreatorItemKey(item)
}
