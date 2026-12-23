package moe.ouom.neriplayer.ui.viewmodel.artist

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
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
import moe.ouom.neriplayer.common.concurrent.RequestGeneration
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorBrowseEndpoint
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorDetail
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemsPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSection
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "NERI-YTCreatorVM"

data class YouTubeMusicCreatorDetailUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val detail: YouTubeMusicCreatorDetail? = null,
    val playbackQueueLoadingSectionKey: String? = null,
    val playbackQueueErrorSectionKey: String? = null,
    val playbackQueueError: UiText? = null
)

class YouTubeMusicCreatorDetailViewModel(
    application: Application,
    private val loadDetail: suspend (YouTubeMusicCreatorSummary) -> YouTubeMusicCreatorDetail = {
        creator -> AppContainer.youtubeMusicClient.getCreatorDetail(creator)
    }
) : AndroidViewModel(application) {
    private val client by lazy { AppContainer.youtubeMusicClient }
    internal var fetchCreatorItems: suspend (YouTubeMusicCreatorBrowseEndpoint, String) -> YouTubeMusicCreatorItemsPage =
        { endpoint, fallbackTitle -> client.getCreatorItems(endpoint, fallbackTitle) }
    internal var fetchCreatorItemsContinuation: suspend (String) -> YouTubeMusicCreatorItemsPage =
        { continuation -> client.getCreatorItemsContinuation(continuation) }
    private val _uiState = MutableStateFlow(YouTubeMusicCreatorDetailUiState())
    val uiState: StateFlow<YouTubeMusicCreatorDetailUiState> = _uiState
    private val _playbackRequests = MutableSharedFlow<YouTubeMusicCreatorPlaybackQueue>()
    internal val playbackRequests: SharedFlow<YouTubeMusicCreatorPlaybackQueue> =
        _playbackRequests.asSharedFlow()

    private var currentCatalogKey: String? = null
    private var currentCreator: YouTubeMusicCreatorSummary? = null
    private var loadJob: Job? = null
    private var playbackQueueJob: Job? = null
    private val requests = RequestGeneration()

    fun start(creator: YouTubeMusicCreatorSummary, forceRefresh: Boolean = false) {
        val catalogKey = YouTubeContentSettings.catalogKey()
        val sameCatalog = catalogKey == currentCatalogKey
        if (
            sameCatalog && !forceRefresh &&
            creator.browseId == currentCreator?.browseId &&
            _uiState.value.detail != null
        ) {
            return
        }
        val request = requests.advance()
        currentCatalogKey = catalogKey
        currentCreator = creator
        loadJob?.cancel()
        playbackQueueJob?.cancel()
        _uiState.value = YouTubeMusicCreatorDetailUiState(
            loading = true,
            detail = _uiState.value.detail?.takeIf {
                sameCatalog && it.header.browseId == creator.browseId
            }
        )
        loadJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) {
                    loadDetail(creator)
                }
                if (!isCurrentRequest(creator.browseId, request)) {
                    return@launch
                }
                _uiState.update { it.copy(detail = detail, loading = false, error = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrentRequest(creator.browseId, request)) {
                    return@launch
                }
                NPLogger.w(TAG, "load creator failed: browseId=${creator.browseId}, force=$forceRefresh", error)
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    error = feedbackText(
                        CoreCommonR.string.youtube_creator_load_failed,
                        failureReason(error)
                    )
                )
            }
        }
    }

    fun retry() {
        currentCreator?.let { start(it, forceRefresh = true) }
    }

    fun playSectionSong(
        section: YouTubeMusicCreatorSection,
        selectedItem: YouTubeMusicCreatorItem
    ) {
        if (playbackQueueJob?.isActive == true) {
            return
        }
        val creatorBrowseId = currentCreator?.browseId ?: return
        val sectionKey = youtubeMusicCreatorSectionKey(section)
        val request = requests.capture()
        playbackQueueJob = viewModelScope.launch {
            markPlaybackQueueLoading(creatorBrowseId, sectionKey, request)
            try {
                val queue = withContext(Dispatchers.IO) {
                    loadYouTubeMusicCreatorPlaybackQueue(
                        section = section,
                        selectedItem = selectedItem,
                        fetchFirstPage = fetchCreatorItems,
                        fetchContinuation = fetchCreatorItemsContinuation
                    )
                } ?: throw IllegalStateException("No playable YouTube Music items")
                if (!isCurrentRequest(creatorBrowseId, request)) {
                    return@launch
                }
                _playbackRequests.emit(queue)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrentRequest(creatorBrowseId, request)) {
                    return@launch
                }
                NPLogger.w(TAG, "load creator playback queue failed: browseId=$creatorBrowseId, section=$sectionKey", error)
                publishPlaybackQueueError(sectionKey, section.title, error)
            } finally {
                clearPlaybackQueueLoading(creatorBrowseId, request)
            }
        }
    }

    private fun isCurrentCreator(browseId: String): Boolean =
        currentCreator?.browseId == browseId && currentCatalogKey == YouTubeContentSettings.catalogKey()

    private fun isCurrentRequest(browseId: String, request: RequestGeneration.Ticket): Boolean =
        request.isCurrent && isCurrentCreator(browseId)

    private fun markPlaybackQueueLoading(
        creatorBrowseId: String,
        sectionKey: String,
        request: RequestGeneration.Ticket
    ) {
        _uiState.update { current ->
            if (!isCurrentRequest(creatorBrowseId, request)) {
                current
            } else {
                current.copy(
                    playbackQueueLoadingSectionKey = sectionKey,
                    playbackQueueErrorSectionKey = null,
                    playbackQueueError = null
                )
            }
        }
    }

    private fun publishPlaybackQueueError(sectionKey: String, sectionTitle: String, error: Exception) {
        _uiState.update { current ->
            current.copy(
                playbackQueueErrorSectionKey = sectionKey,
                playbackQueueError = creatorItemsError(sectionTitle, error)
            )
        }
    }

    private fun clearPlaybackQueueLoading(creatorBrowseId: String, request: RequestGeneration.Ticket) {
        if (isCurrentRequest(creatorBrowseId, request)) {
            _uiState.update { current ->
                current.copy(playbackQueueLoadingSectionKey = null)
            }
        }
    }

    private fun creatorItemsError(sectionTitle: String, error: Exception): UiText {
        return feedbackText(
            CoreCommonR.string.youtube_creator_items_load_failed,
            sectionTitle,
            failureReason(error)
        )
    }
}

internal fun YouTubeMusicCreatorItem.toCreatorSongItem(): SongItem? {
    if (videoId.isBlank()) {
        return null
    }
    val displayArtist = artist.ifBlank { subtitle }
        .ifBlank { "YouTube" }
    val displayAlbum = album.ifBlank { "YouTube Music" }
    val cover = coverUrl.ifBlank { youtubeMusicThumbnailUrl(videoId) }
    return SongItem(
        youtubeContentLabel = contentLabel,
        id = stableYouTubeMusicId(videoId),
        name = title,
        artist = displayArtist,
        album = displayAlbum,
        albumId = stableYouTubeMusicId("$videoId|$displayAlbum"),
        durationMs = durationMs,
        coverUrl = cover,
        mediaUri = buildYouTubeMusicMediaUri(videoId),
        originalName = title,
        originalArtist = displayArtist,
        originalCoverUrl = cover,
        channelId = "youtubeMusic",
        audioId = videoId
    )
}

internal fun YouTubeMusicCreatorItem.toCreatorPlaylist(): YouTubeMusicPlaylist? {
    if (browseId.isBlank()) {
        return null
    }
    return YouTubeMusicPlaylist(
        browseId = browseId,
        playlistId = playlistId.ifBlank {
            browseId.removePrefix("VL")
        },
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        trackCount = 0
    )
}

internal fun YouTubeMusicCreatorItem.toCreatorSummary(): YouTubeMusicCreatorSummary? {
    if (browseId.isBlank()) {
        return null
    }
    return YouTubeMusicCreatorSummary(
        browseId = browseId,
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        channelId = browseId.takeIf { it.startsWith("UC") }.orEmpty()
    )
}
