package moe.ouom.neriplayer.ui.viewmodel.tab

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.viewmodel.tab/ExploreViewModel
 * Created: 2025/8/11
 */

import android.content.Context
import androidx.compose.runtime.Immutable
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.core.player.persistence.toSongItem
import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliPartSong
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.artist.toCreatorPlaylist
import moe.ouom.neriplayer.ui.i18n.failureReason
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchFilter
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchCursor
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResultType
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.viewmodel.mod.ModSearchWords
import moe.ouom.neriplayer.ui.viewmodel.mod.adjustedByMods
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager.biliClient
import moe.ouom.neriplayer.core.player.PlayerManager.neteaseClient
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastMapping
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetail
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.ui.component.common.StoredTab
import moe.ouom.neriplayer.util.search.searchValues
import org.json.JSONObject
import moe.ouom.neriplayer.ui.component.status.youTubeSignInHelps

private const val TAG = "NERI-ExploreVM"
private const val NETEASE_SEARCH_PAGE_SIZE = 30
/** 网易云搜索接口里「播客/电台」的 type */
private const val NETEASE_PODCAST_SEARCH_API_TYPE = 1009
private const val BILI_RESOURCE_TYPE_COLLECTION = 21

/**
 * Tag key to Chinese API category mapping
 */
val TAG_TO_API_CATEGORY = mapOf(
    "tag_all" to "全部",
    "tag_pop" to "流行",
    "tag_soundtrack" to "影视原声",
    "tag_chinese" to "华语",
    "tag_nostalgia" to "怀旧",
    "tag_rock" to "摇滚",
    "tag_acg" to "ACG",
    "tag_western" to "欧美",
    "tag_fresh" to "清新",
    "tag_night" to "夜晚",
    "tag_children" to "儿童",
    "tag_folk" to "民谣",
    "tag_japanese" to "日语",
    "tag_romantic" to "浪漫",
    "tag_study" to "学习",
    "tag_korean" to "韩语",
    "tag_work" to "工作",
    "tag_electronic" to "电子",
    "tag_cantonese" to "粤语",
    "tag_dance" to "舞曲",
    "tag_sad" to "伤感",
    "tag_game" to "游戏",
    "tag_afternoon_tea" to "下午茶",
    "tag_healing" to "治愈",
    "tag_rap" to "说唱",
    "tag_light_music" to "轻音乐"
)

/** 探索页的来源。[storageKey] 存进设置，改了会丢掉用户排好的顺序 */
sealed class SearchSource(override val storageKey: String) : StoredTab {
    data object YOUTUBE_MUSIC : SearchSource("youtube_music")
    data object NETEASE : SearchSource("netease")
    data object NETEASE_PODCAST : SearchSource("netease_podcast")
    data object BILIBILI : SearchSource("bilibili")
    data object MUSIC_SERVER : SearchSource("my_music")
    data object LINK_RECOGNITION : SearchSource("links")
    /** 每个模组音源各占一个，[tab] 是它的编号 */
    data class Mod(val tab: String) : SearchSource("mod:$tab")

    /** 内容由自己的标签页去取，不经过这里的搜索 */
    val browsesItself: Boolean get() = this is Mod || this == MUSIC_SERVER

    companion object {
        val entries: List<SearchSource> get() = listOf(YOUTUBE_MUSIC, NETEASE, NETEASE_PODCAST, BILIBILI, MUSIC_SERVER, LINK_RECOGNITION)
    }
}

/**
 * 探索页搜索类型标签的统一槽位
 * 各平台的类型枚举都按这里的先后声明, 平台没有的槽位直接跳过,
 * 这样切换平台时同一种类型始终排在相同的相对位置
 */
enum class ExploreSearchTypeSlot {
    SONG,
    VIDEO,
    AUTHOR,
    ALBUM,
    PLAYLIST,
    COMMUNITY_PLAYLIST
}

enum class NeteaseExploreSearchType(val apiType: Int, val slot: ExploreSearchTypeSlot) {
    SONG(apiType = 1, slot = ExploreSearchTypeSlot.SONG),
    ARTIST(apiType = 100, slot = ExploreSearchTypeSlot.AUTHOR),
    PLAYLIST(apiType = 1000, slot = ExploreSearchTypeSlot.PLAYLIST)
}

enum class BilibiliExploreSearchType(val slot: ExploreSearchTypeSlot) {
    SONG(ExploreSearchTypeSlot.SONG),
    VIDEO(ExploreSearchTypeSlot.VIDEO),
    CREATOR(ExploreSearchTypeSlot.AUTHOR)
}

enum class YouTubeExploreSearchType(
    val filter: YouTubeMusicSearchFilter?,
    val slot: ExploreSearchTypeSlot
) {
    SONG(YouTubeMusicSearchFilter.Song, ExploreSearchTypeSlot.SONG),
    VIDEO(YouTubeMusicSearchFilter.Video, ExploreSearchTypeSlot.VIDEO),
    CREATOR(null, ExploreSearchTypeSlot.AUTHOR),
    ALBUM(YouTubeMusicSearchFilter.Album, ExploreSearchTypeSlot.ALBUM),
    FEATURED_PLAYLIST(YouTubeMusicSearchFilter.FeaturedPlaylist, ExploreSearchTypeSlot.PLAYLIST),
    COMMUNITY_PLAYLIST(YouTubeMusicSearchFilter.CommunityPlaylist, ExploreSearchTypeSlot.COMMUNITY_PLAYLIST)
}

@Immutable
data class NeteaseSearchArtistResult(
    val artist: NeteaseArtistSummary,
    val picUrl: String?,
    val musicSize: Int,
    val albumSize: Int
)

data class BiliSearchVideoMeta(
    val titleHtml: String = "",
    val playCount: Long? = null,
    val danmakuCount: Long? = null
)

sealed class ExploreSearchResult {
    abstract val stableKey: String

    data class Song(
        val song: SongItem,
        val biliMeta: BiliSearchVideoMeta? = null
    ) : ExploreSearchResult() {
        override val stableKey: String = listOfNotNull(
            "song",
            song.channelId,
            song.audioId,
            song.subAudioId,
            song.mediaUri,
            song.id.toString()
        ).joinToString("|")
    }

    data class Playlist(val playlist: PlaylistSummary) : ExploreSearchResult() {
        override val stableKey: String = "netease|playlist|${playlist.id}"
    }

    data class YouTubePlaylist(val playlist: YouTubeMusicPlaylist) : ExploreSearchResult() {
        override val stableKey: String = "youtubeMusic|playlist|${playlist.playlistId.ifBlank { playlist.browseId }}"
    }

    data class BilibiliPlaylist(val playlist: BiliPlaylist) : ExploreSearchResult() {
        override val stableKey: String =
            "bilibili|playlist|${playlist.kind}|${playlist.mediaId}|${playlist.mid}"
    }

    data class BilibiliCreator(val creator: BiliUploaderSummary) : ExploreSearchResult() {
        override val stableKey: String = "bilibili|creator|${creator.mid}"
    }

    data class Artist(val result: NeteaseSearchArtistResult) : ExploreSearchResult() {
        override val stableKey: String = "netease|artist|${result.artist.id}"
    }

    data class PodcastRadio(val radio: NeteasePodcastRadio) : ExploreSearchResult() {
        override val stableKey: String = "netease|podcast|${radio.id}"
    }

    data class YouTubeCreator(val creator: YouTubeMusicCreatorSummary) : ExploreSearchResult() {
        override val stableKey: String = "youtubeMusic|creator|${creator.browseId}"
    }

    /** 模组平台的歌单、专辑或者歌手 */
    data class ModCollection(val target: ModTarget) : ExploreSearchResult() {
        override val stableKey: String = "mod|${target.kind.id}|${target.modId}|${target.id}"
    }

    data class Notice(
        val title: String,
        val message: String
    ) : ExploreSearchResult() {
        override val stableKey: String = "notice|$title|$message"
    }
}

data class ExploreUiState(
    val loading: Boolean = false,
    val error: UiText? = null,
    val playlists: List<PlaylistSummary> = emptyList(),
    val selectedTag: String = "tag_all",  // String resource key
    val searching: Boolean = false,
    val searchError: UiText? = null,
    val searchResults: List<SongItem> = emptyList(),
    val searchItems: List<ExploreSearchResult> = emptyList(),
    val searchHasMore: Boolean = false,
    val searchLoadingMore: Boolean = false,
    val searchLoadMoreError: UiText? = null,
    val searchPage: Int = 0,
    val searchKeyword: String = "",
    val searchDisplayQuery: String = "",
    val selectedSearchSource: SearchSource = SearchSource.NETEASE,
    // 首个浏览默认来源应用前, selectedSearchSource 只是构造时的临时值, 国际版随后会切走
    val browseSourceSettled: Boolean = false,
    val selectedNeteaseSearchType: NeteaseExploreSearchType = NeteaseExploreSearchType.SONG,
    val selectedBilibiliSearchType: BilibiliExploreSearchType = BilibiliExploreSearchType.SONG,
    val selectedYouTubeMusicSearchType: YouTubeExploreSearchType = YouTubeExploreSearchType.SONG,
    val isNeteaseLoggedIn: Boolean = false,
    val ytMusicPlaylists: List<YouTubeMusicPlaylist> = emptyList(),
    val ytMusicPlaylistsLoading: Boolean = false,
    val ytMusicPlaylistsError: UiText? = null,
    val ytMusicSignInHelps: Boolean = false
)

internal fun isNeteaseExploreSearchAvailable(authState: SavedCookieAuthState): Boolean {
    return authState != SavedCookieAuthState.Missing
}

internal fun ExploreUiState.withNeteaseAuthRequired(error: UiText): ExploreUiState = copy(
    searching = false,
    searchError = error,
    searchResults = emptyList(),
    searchItems = emptyList(),
    searchHasMore = false,
    searchLoadingMore = false,
    searchLoadMoreError = null,
    searchPage = 0
)

internal fun ExploreUiState.withYouTubeDisabled(): ExploreUiState {
    val searchState = if (selectedSearchSource == SearchSource.YOUTUBE_MUSIC) {
        copy(
            selectedSearchSource = SearchSource.NETEASE,
            searching = false,
            searchResults = emptyList(),
            searchItems = emptyList(),
            searchHasMore = false,
            searchLoadingMore = false,
            searchLoadMoreError = null,
            searchPage = 0,
            searchKeyword = "",
            searchDisplayQuery = "",
            searchError = null
        )
    } else {
        this
    }
    return searchState.copy(
        ytMusicPlaylists = emptyList(),
        ytMusicPlaylistsLoading = false,
        ytMusicPlaylistsError = null
    )
}

internal fun rankExploreSongSearchResults(
    query: String,
    songs: List<SongItem>
): List<SongItem> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isBlank() || songs.size <= 1) return songs

    val scoredSongs = songs.mapIndexed { index, song ->
        RankedSongSearchResult(
            song = song,
            index = index,
            score = SearchTextMatcher.score(normalizedQuery, song.searchTokens())
        )
    }
    val matchedSongs = scoredSongs.filter { it.score != null }
    if (matchedSongs.isEmpty()) return songs

    return matchedSongs
        .sortedWith(
            compareBy<RankedSongSearchResult> { it.score ?: Int.MAX_VALUE }
                .thenBy { it.index }
        )
        .map { it.song } +
        scoredSongs
            .filter { it.score == null }
            .map { it.song }
}

private data class RankedSongSearchResult(
    val song: SongItem,
    val index: Int,
    val score: Int?
)

private fun SongItem.searchTokens(): List<Any?> {
    return searchValues()
}

internal fun mergeExploreSearchResults(
    existing: List<ExploreSearchResult>,
    incoming: List<ExploreSearchResult>
): List<ExploreSearchResult> {
    if (existing.isEmpty()) return incoming.distinctBy { it.stableKey }
    if (incoming.isEmpty()) return existing

    val seen = existing.mapTo(mutableSetOf()) { it.stableKey }
    val merged = ArrayList<ExploreSearchResult>(existing.size + incoming.size)
    merged += existing
    incoming.forEach { item ->
        if (seen.add(item.stableKey)) {
            merged += item
        }
    }
    return merged
}

internal fun searchSongItems(items: List<ExploreSearchResult>): List<SongItem> {
    return items.mapNotNull { (it as? ExploreSearchResult.Song)?.song }
}

internal fun hasMoreExploreSearchResults(
    totalCount: Int?,
    loadedCount: Int,
    pageItemCount: Int,
    pageSize: Int
): Boolean {
    return if (totalCount != null) {
        loadedCount < totalCount
    } else {
        pageItemCount >= pageSize
    }
}

internal fun shouldLoadExploreSearchMore(
    resultCount: Int,
    lastVisibleItemIndex: Int?,
    hasMore: Boolean,
    searching: Boolean,
    loadingMore: Boolean,
    loadMoreFailed: Boolean = false,
    prefetchDistance: Int = 6
): Boolean {
    if (!hasMore || searching || loadingMore || loadMoreFailed || resultCount <= 0) return false
    val lastVisible = lastVisibleItemIndex ?: return false
    return lastVisible >= resultCount - prefetchDistance
}

internal data class ExploreSearchFetchResult(
    val items: List<ExploreSearchResult>,
    val page: Int,
    val hasMore: Boolean,
    val nextYouTubeCursor: YouTubeMusicSearchCursor? = null
) {
    val songs: List<SongItem> = searchSongItems(items)
}

class ExploreViewModel @JvmOverloads constructor(
    application: Application,
    neteaseCookieRepository: () -> NeteaseCookieRepository = { AppContainer.neteaseCookieRepo },
    youtubeEnabledFlow: () -> Flow<Boolean> = { AppContainer.settingsRepo.youtubeEnabledFlow },
    private val highQualityClient: () -> NeteaseClient = { neteaseClient },
    localOnlyModeFlow: () -> Flow<Boolean> = { AppContainer.settingsRepo.localOnlyModeFlow }
) : AndroidViewModel(application) {
    private val baseApplication = application
    private val app: Context get() = LanguageManager.applyLanguage(baseApplication)
    private val neteaseRepo = neteaseCookieRepository()
    private var highQualityLoadJob: Job? = null

    @VisibleForTesting
    internal fun highQualityLoadJobForTest(): Job? = highQualityLoadJob

    private var browseDefault: SearchSource? = null
    private var lastBrowseCatalog: Pair<String, String>? = null
    private var highQualityLoadCookies: Map<String, String>? = null
    private var searchJob: Job? = null
    private var searchMoreJob: Job? = null
    private var highQualityInterrupted = false
    private val modSearchWords = ModSearchWords { source, query -> AppContainer.mods.lists.query(source, query) }
    private var ytMusicPlaylistsJob: Job? = null
    private var ytMusicPlaylistsPending = false
    private var searchRequestVersion = 0L
    private var nextYouTubeSearchCursor: YouTubeMusicSearchCursor? = null
    private var youtubeEnabled = YouTubeFeatureGate.isEnabled()

    val uiState: StateFlow<ExploreUiState>
        field = MutableStateFlow(ExploreUiState())

    init {
        viewModelScope.launch {
            neteaseRepo.authHealthFlow.collect { health ->
                val isLoggedIn = isNeteaseExploreSearchAvailable(health.state)
                val currentState = uiState.value
                if (
                    !isLoggedIn &&
                    currentState.selectedSearchSource == SearchSource.NETEASE &&
                    currentState.searchKeyword.isNotBlank()
                ) {
                    clearNeteaseSearchForAuthRequired()
                }
                uiState.value = uiState.value.copy(isNeteaseLoggedIn = isLoggedIn)
            }
        }
        viewModelScope.launch {
            neteaseRepo.cookieFlow.drop(1).collectLatest {
                if (uiState.value.selectedSearchSource != SearchSource.NETEASE) {
                    highQualityLoadJob?.cancel()
                    uiState.value = uiState.value.copy(playlists = emptyList(), loading = false)
                    return@collectLatest
                }
                // 只听本地音乐时没有探索页，等它回来再取
                localOnlyModeFlow().first { localOnly -> !localOnly }
                NPLogger.d(TAG, "cookieFlow updated, reload high quality playlists tag=${uiState.value.selectedTag}")
                loadHighQuality()
            }
        }
        viewModelScope.launch { localOnlyModeFlow().collect(::onLocalOnlyChanged) }
        viewModelScope.launch {
            youtubeEnabledFlow().collect { enabled ->
                youtubeEnabled = enabled
                if (!enabled) {
                    disableYouTubeSource()
                }
            }
        }
    }

    /** 探索页收起时停下正在进行的请求，被打断的歌单等它回来再取 */
    private fun onLocalOnlyChanged(localOnly: Boolean) {
        if (localOnly) {
            highQualityInterrupted = uiState.value.loading
            highQualityLoadJob?.cancel()
            uiState.value = uiState.value.copy(loading = false)
            if (searchJob?.isActive == true || searchMoreJob?.isActive == true) clearSearch()
        } else if (highQualityInterrupted) {
            highQualityInterrupted = false
            loadHighQuality()
        }
    }

    fun applyBrowseDefault(source: SearchSource, searchQuery: String) {
        if (browseDefault == source) return
        val previous = browseDefault
        browseDefault = source
        if (searchQuery.isBlank() && (previous == null || uiState.value.selectedSearchSource == previous)) {
            setSearchSource(source)
        }
        if (!uiState.value.browseSourceSettled) {
            uiState.value = uiState.value.copy(browseSourceSettled = true)
        }
    }

    fun updateYouTubeBrowseContext(catalogKey: String, accountKey: String) {
        val current = catalogKey to accountKey
        if (current == lastBrowseCatalog) return
        val hadContext = lastBrowseCatalog != null
        lastBrowseCatalog = current
        val state = uiState.value
        val hideSelectedVideos = state.selectedYouTubeMusicSearchType == YouTubeExploreSearchType.VIDEO &&
            YouTubeContentSettings.preferences.value.hideMusicVideos
        if (!hadContext && !hideSelectedVideos) return
        ytMusicPlaylistsJob?.cancel()
        ytMusicPlaylistsJob = null
        ytMusicPlaylistsPending = false
        uiState.value = state.copy(
            selectedYouTubeMusicSearchType = if (hideSelectedVideos) YouTubeExploreSearchType.SONG else state.selectedYouTubeMusicSearchType,
            ytMusicPlaylists = emptyList(),
            ytMusicPlaylistsLoading = false,
            ytMusicPlaylistsError = null
        )
        if (youtubeEnabled && state.selectedSearchSource == SearchSource.YOUTUBE_MUSIC && state.searchKeyword.isNotBlank()) {
            search(state.searchKeyword, state.searchDisplayQuery)
        }
    }

    /** 设置当前搜索源 */
    fun setSearchSource(source: SearchSource) {
        if (source == SearchSource.YOUTUBE_MUSIC && !youtubeEnabled) return
        if (source == uiState.value.selectedSearchSource) return
        NPLogger.d(TAG, "setSearchSource: ${uiState.value.selectedSearchSource} -> $source")
        clearSearch(uiState.value.copy(selectedSearchSource = source))
    }

    fun setNeteaseSearchType(type: NeteaseExploreSearchType) {
        if (type == uiState.value.selectedNeteaseSearchType) return
        NPLogger.d(TAG, "setNeteaseSearchType: ${uiState.value.selectedNeteaseSearchType} -> $type")
        clearSearch(uiState.value.copy(selectedNeteaseSearchType = type))
    }

    fun setBilibiliSearchType(type: BilibiliExploreSearchType) {
        val state = uiState.value
        if (type == state.selectedBilibiliSearchType) return
        clearSearch(state.copy(selectedBilibiliSearchType = type))
    }

    fun setYouTubeMusicSearchType(type: YouTubeExploreSearchType) {
        if (type == uiState.value.selectedYouTubeMusicSearchType) return
        NPLogger.d(TAG, "setYouTubeMusicSearchType: ${uiState.value.selectedYouTubeMusicSearchType} -> $type")
        clearSearch(uiState.value.copy(selectedYouTubeMusicSearchType = type))
    }

    private fun clearSearch(state: ExploreUiState = uiState.value) {
        searchJob?.cancel()
        searchMoreJob?.cancel()
        invalidateSearchRequest()
        uiState.value = state.copy(
            searching = false,
            searchError = null,
            searchResults = emptyList(),
            searchItems = emptyList(),
            searchHasMore = false,
            searchLoadingMore = false,
            searchLoadMoreError = null,
            searchPage = 0,
            searchKeyword = "",
            searchDisplayQuery = ""
        )
    }

    /** 统一搜索入口 */
    fun search(keyword: String, displayQuery: String = keyword) {
        val apiKeyword = keyword.trim()
        val matchQuery = displayQuery.trim().ifBlank { apiKeyword }
        if (apiKeyword.isBlank()) {
            NPLogger.d(TAG, "search cleared because keyword is blank")
            clearSearch()
            return
        }
        val source = uiState.value.selectedSearchSource
        if (source.browsesItself) {
            clearSearch()
            return
        }
        val requestVersion = beginSearchRequest(apiKeyword, matchQuery)
        NPLogger.d(
            TAG,
            "search start: source=$source, request=$requestVersion, keyword=$apiKeyword, display=$matchQuery"
        )
        when (source) {
            SearchSource.NETEASE -> searchNetease(apiKeyword, matchQuery, requestVersion)
            SearchSource.NETEASE_PODCAST -> searchPodcast(apiKeyword, matchQuery, requestVersion)
            SearchSource.BILIBILI -> searchBilibili(apiKeyword, matchQuery, requestVersion)
            SearchSource.YOUTUBE_MUSIC -> searchYouTubeMusic(apiKeyword, matchQuery, requestVersion)
            SearchSource.MUSIC_SERVER, is SearchSource.Mod -> Unit
            SearchSource.LINK_RECOGNITION -> searchRecognizedLink(apiKeyword, requestVersion)
        }
    }

    fun loadMoreSearchResults() {
        val state = uiState.value
        val source = state.selectedSearchSource
        if (source.browsesItself) return
        if ((source == SearchSource.NETEASE || source == SearchSource.NETEASE_PODCAST) && !isNeteaseSearchAllowed()) {
            clearNeteaseSearchForAuthRequired()
            return
        }
        if (
            state.searchKeyword.isBlank() ||
            !state.searchHasMore ||
            state.searching ||
            state.searchLoadingMore ||
            searchMoreJob?.isActive == true
        ) {
            return
        }

        val neteaseType = state.selectedNeteaseSearchType
        val youtubeCursor = nextYouTubeSearchCursor
        if (source == SearchSource.YOUTUBE_MUSIC && youtubeCursor == null) return
        val keyword = state.searchKeyword
        val matchQuery = state.searchDisplayQuery.ifBlank { keyword }
        val nextPage = state.searchPage + 1
        val requestVersion = searchRequestVersion
        uiState.value = state.copy(searchLoadingMore = true, searchLoadMoreError = null)
        NPLogger.d(
            TAG,
            "search load more: source=$source, request=$requestVersion, keyword=$keyword, page=$nextPage"
        )
        searchMoreJob = viewModelScope.launch {
            try {
                if ((source == SearchSource.NETEASE || source == SearchSource.NETEASE_PODCAST) && !isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                val result = when (source) {
                    SearchSource.NETEASE -> fetchNeteaseSearchPage(
                        keyword = keyword,
                        matchQuery = matchQuery,
                        page = nextPage,
                        type = neteaseType
                    )
                    SearchSource.NETEASE_PODCAST -> fetchPodcastSearchPage(
                        keyword = keyword,
                        page = nextPage
                    )
                    SearchSource.BILIBILI -> fetchBilibiliSearchPage(
                        keyword = keyword,
                        matchQuery = matchQuery,
                        page = nextPage,
                        type = state.selectedBilibiliSearchType
                    )
                    SearchSource.YOUTUBE_MUSIC -> fetchYouTubeSearchPage(
                        keyword, matchQuery, state.selectedYouTubeMusicSearchType, nextPage, youtubeCursor
                    )
                    SearchSource.MUSIC_SERVER, is SearchSource.Mod,
                    SearchSource.LINK_RECOGNITION -> return@launch
                }
                if ((source == SearchSource.NETEASE || source == SearchSource.NETEASE_PODCAST) && !isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                updateSearchStateIfCurrent(requestVersion, source) {
                    val merged = mergeExploreSearchResults(it.searchItems, result.items)
                    nextYouTubeSearchCursor = result.nextYouTubeCursor
                    it.copy(
                        searching = false,
                        searchLoadingMore = false,
                        searchLoadMoreError = null,
                        searchError = null,
                        searchItems = merged,
                        searchResults = searchSongItems(merged),
                        searchPage = result.page,
                        searchHasMore = result.hasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(
                    TAG,
                    "search load more failed: source=$source, request=$requestVersion, keyword=$keyword, page=$nextPage",
                    e
                )
                updateSearchStateIfCurrent(requestVersion, source) {
                    it.copy(
                        searchLoadingMore = false,
                        searchLoadMoreError = searchErrorMessage(source, e),
                        searchHasMore = true
                    )
                }
            }
        }
    }

    private fun searchBilibili(keyword: String, matchQuery: String, requestVersion: Long) {
        val type = uiState.value.selectedBilibiliSearchType
        searchJob = viewModelScope.launch {
            try {
                val result = fetchBilibiliSearchPage(keyword, matchQuery, page = 1, type = type)
                NPLogger.d(
                    TAG,
                    "search Bilibili success: request=$requestVersion, keyword=$keyword, count=${result.items.size}, page=${result.page}, hasMore=${result.hasMore}"
                )
                updateSearchStateIfCurrent(requestVersion, SearchSource.BILIBILI) {
                    it.copy(
                        searching = false,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchResults = result.songs,
                        searchItems = result.items,
                        searchPage = result.page,
                        searchHasMore = result.hasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(
                    TAG,
                    "search Bilibili failed: request=$requestVersion, keyword=$keyword",
                    e
                )
                updateSearchStateIfCurrent(requestVersion, SearchSource.BILIBILI) {
                    it.copy(
                        searching = false,
                        searchError = feedbackText(
                            CoreCommonR.string.error_bilibili_search,
                            failureReason(e)
                        ),
                        searchResults = emptyList(),
                        searchItems = emptyList(),
                        searchHasMore = false,
                        searchLoadingMore = false,
                        searchLoadMoreError = null,
                        searchPage = 0
                    )
                }
            }
        }
    }

    private suspend fun fetchBilibiliSearchPage(
        keyword: String,
        matchQuery: String,
        page: Int,
        type: BilibiliExploreSearchType
    ): ExploreSearchFetchResult = withContext(Dispatchers.IO) {
        val words = modSearchWords.of("bilibili", keyword, page)
        biliClient.fetchExplorePage(words, if (words == keyword) matchQuery else words, page, type).adjustedByMods("bilibili", keyword)
    }

    private fun beginSearchRequest(keyword: String, displayQuery: String): Long {
        searchJob?.cancel()
        searchMoreJob?.cancel()
        val requestVersion = invalidateSearchRequest()
        uiState.value = uiState.value.copy(
            searching = true,
            searchError = null,
            searchResults = emptyList(),
            searchItems = emptyList(),
            searchHasMore = false,
            searchLoadingMore = false,
            searchLoadMoreError = null,
            searchPage = 0,
            searchKeyword = keyword,
            searchDisplayQuery = displayQuery
        )
        return requestVersion
    }

    private fun invalidateSearchRequest(): Long {
        nextYouTubeSearchCursor = null
        searchRequestVersion += 1
        return searchRequestVersion
    }

    private fun isSearchRequestCurrent(requestVersion: Long, source: SearchSource): Boolean {
        val currentState = uiState.value
        return searchRequestVersion == requestVersion && currentState.selectedSearchSource == source
    }

    private inline fun updateSearchStateIfCurrent(
        requestVersion: Long,
        source: SearchSource,
        transform: (ExploreUiState) -> ExploreUiState
    ) {
        if (!isSearchRequestCurrent(requestVersion, source)) {
            val currentState = uiState.value
            NPLogger.d(
                TAG,
                "drop stale search update: source=$source, request=$requestVersion, currentRequest=$searchRequestVersion, currentSource=${currentState.selectedSearchSource}"
            )
            return
        }
        uiState.value = transform(uiState.value)
    }

    fun loadHighQuality(cat: String? = null) {
        val currentState = uiState.value
        val realCat = cat ?: currentState.selectedTag
        val cookies = neteaseRepo.getCookiesOnce()
        if (
            highQualityLoadJob?.isActive == true &&
            currentState.loading &&
            currentState.selectedTag == realCat &&
            highQualityLoadCookies == cookies
        ) {
            return
        }
        val previousTag = currentState.selectedTag
        val previousPlaylists = currentState.playlists

        highQualityLoadJob?.cancel()
        highQualityLoadCookies = cookies.toMap()
        uiState.value = currentState.copy(
            loading = true,
            error = null,
            selectedTag = realCat
        )
        NPLogger.d(
            TAG,
            "loadHighQuality start: tag=$realCat, apiCategory=${TAG_TO_API_CATEGORY[realCat] ?: realCat}, previousCount=${previousPlaylists.size}"
        )
        highQualityLoadJob = viewModelScope.launch {
            try {
                // Convert tag key to Chinese API category
                val apiCategory = TAG_TO_API_CATEGORY[realCat] ?: realCat
                val raw = withContext(Dispatchers.IO) {
                    highQualityClient().getHighQualityPlaylists(apiCategory, 50, 0L)
                }
                val mapped = parseExploreHighQualityPlaylists(raw)
                NPLogger.d(TAG, "loadHighQuality success: tag=$realCat, count=${mapped.size}")

                uiState.value = uiState.value.copy(
                    loading = false,
                    error = null,
                    playlists = mapped,
                    selectedTag = realCat
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shouldRestorePreviousContent = previousPlaylists.isNotEmpty() && realCat != previousTag
                NPLogger.e(
                    TAG,
                    "loadHighQuality failed: tag=$realCat, restorePrevious=$shouldRestorePreviousContent",
                    e
                )
                uiState.value = uiState.value.copy(
                    loading = false,
                    error = feedbackText(
                        CoreCommonR.string.error_load_playlist,
                        failureReason(e)
                    ),
                    playlists = if (shouldRestorePreviousContent) previousPlaylists else emptyList(),
                    selectedTag = if (shouldRestorePreviousContent) previousTag else realCat
                )
            }
        }
    }

    /** 搜索网易云歌曲 */
    private fun searchNetease(keyword: String, matchQuery: String, requestVersion: Long) {
        if (!isNeteaseSearchAllowed()) {
            clearNeteaseSearchForAuthRequired()
            return
        }
        val type = uiState.value.selectedNeteaseSearchType
        searchJob = viewModelScope.launch {
            try {
                if (!isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                val result = fetchNeteaseSearchPage(keyword, matchQuery, page = 1, type = type)
                if (!isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                NPLogger.d(
                    TAG,
                    "search Netease success: request=$requestVersion, keyword=$keyword, type=$type, count=${result.items.size}, hasMore=${result.hasMore}"
                )
                updateSearchStateIfCurrent(requestVersion, SearchSource.NETEASE) {
                    it.copy(
                        searching = false,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchResults = result.songs,
                        searchItems = result.items,
                        searchPage = result.page,
                        searchHasMore = result.hasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(
                    TAG,
                    "search Netease failed: request=$requestVersion, keyword=$keyword",
                    e
                )
                updateSearchStateIfCurrent(requestVersion, SearchSource.NETEASE) {
                    it.copy(
                        searching = false,
                        searchError = searchErrorMessage(SearchSource.NETEASE, e),
                        searchResults = emptyList(),
                        searchItems = emptyList(),
                        searchHasMore = false,
                        searchLoadingMore = false,
                        searchLoadMoreError = null,
                        searchPage = 0
                    )
                }
            }
        }
    }

    /** 搜索网易云播客：按关键词搜索播客节目 */
    private fun searchPodcast(keyword: String, matchQuery: String, requestVersion: Long) {
        if (!isNeteaseSearchAllowed()) {
            clearNeteaseSearchForAuthRequired()
            return
        }
        searchJob = viewModelScope.launch {
            try {
                if (!isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                val result = fetchPodcastSearchPage(keyword, page = 1)
                if (!isNeteaseSearchAllowed()) {
                    clearNeteaseSearchForAuthRequired()
                    return@launch
                }
                NPLogger.d(
                    TAG,
                    "search podcast success: request=$requestVersion, keyword=$keyword, count=${result.items.size}, hasMore=${result.hasMore}"
                )
                updateSearchStateIfCurrent(requestVersion, SearchSource.NETEASE_PODCAST) {
                    it.copy(
                        searching = false,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchResults = result.songs,
                        searchItems = result.items,
                        searchPage = result.page,
                        searchHasMore = result.hasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(TAG, "search podcast failed: request=$requestVersion, keyword=$keyword", e)
                updateSearchStateIfCurrent(requestVersion, SearchSource.NETEASE_PODCAST) {
                    it.copy(
                        searching = false,
                        searchError = searchErrorMessage(SearchSource.NETEASE_PODCAST, e),
                        searchResults = emptyList(),
                        searchItems = emptyList(),
                        searchHasMore = false,
                        searchLoadingMore = false,
                        searchLoadMoreError = null,
                        searchPage = 0
                    )
                }
            }
        }
    }

    private fun isNeteaseSearchAllowed(): Boolean {
        return isNeteaseExploreSearchAvailable(neteaseRepo.getAuthHealthOnce().state)
    }

    private fun clearNeteaseSearchForAuthRequired() {
        searchJob?.cancel()
        searchMoreJob?.cancel()
        invalidateSearchRequest()
        uiState.value = uiState.value.withNeteaseAuthRequired(
            error = feedbackText(CoreCommonR.string.netease_login_required_search)
        )
    }

    private fun searchRecognizedLink(input: String, requestVersion: Long) {
        searchJob = viewModelScope.launch {
            try {
                val target = recognizeExploreLink(input)
                val item = withContext(Dispatchers.IO) {
                    if (target != null) resolveExploreLinkTarget(target) else openModLink(input, AppContainer.mods.sources.links)
                }
                if (item == null) {
                    NPLogger.w(TAG, "link not recognized: request=$requestVersion, inputLength=${input.length}")
                    updateSearchStateIfCurrent(requestVersion, SearchSource.LINK_RECOGNITION) {
                        it.copy(
                            searching = false,
                            searchError = feedbackText(CoreCommonR.string.explore_link_invalid),
                            searchResults = emptyList(),
                            searchItems = emptyList(),
                            searchHasMore = false,
                            searchPage = 0
                        )
                    }
                    return@launch
                }

                NPLogger.d(TAG, "link recognized: request=$requestVersion, target=$target, item=${item.stableKey}")
                updateSearchStateIfCurrent(requestVersion, SearchSource.LINK_RECOGNITION) {
                    val items = listOf(item)
                    it.copy(
                        searching = false,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchResults = searchSongItems(items),
                        searchItems = items,
                        searchPage = 1,
                        searchHasMore = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(TAG, "link recognition failed: request=$requestVersion, input=$input", e)
                updateSearchStateIfCurrent(requestVersion, SearchSource.LINK_RECOGNITION) {
                    it.copy(
                        searching = false,
                        searchError = feedbackText(
                            CoreCommonR.string.error_link_recognition,
                            failureReason(e)
                        ),
                        searchResults = emptyList(),
                        searchItems = emptyList(),
                        searchHasMore = false,
                        searchLoadingMore = false,
                        searchLoadMoreError = null,
                        searchPage = 0
                    )
                }
            }
        }
    }

    private suspend fun resolveExploreLinkTarget(target: ExploreLinkTarget): ExploreSearchResult {
        return when (target) {
            is ExploreLinkTarget.NeteaseSong -> ExploreSearchResult.Song(
                fetchLinkedNeteaseSong(target.id)
            )
            is ExploreLinkTarget.NeteasePlaylist -> ExploreSearchResult.Playlist(
                fetchLinkedNeteasePlaylist(target.id)
            )
            is ExploreLinkTarget.NeteaseArtist -> ExploreSearchResult.Artist(
                fetchLinkedNeteaseArtist(target.id)
            )
            is ExploreLinkTarget.NeteaseShortLink -> resolveExploreLinkTarget(
                resolveNeteaseShortLink(target.url)
            )
            is ExploreLinkTarget.BiliVideo -> fetchLinkedBiliVideo(target)
            is ExploreLinkTarget.BiliFavoriteFolder -> ExploreSearchResult.BilibiliPlaylist(
                fetchLinkedBiliFavoriteFolder(target.mediaId)
            )
            is ExploreLinkTarget.BiliFavoriteFolderByOwner -> ExploreSearchResult.BilibiliPlaylist(
                fetchLinkedBiliFavoriteFolder(target.ownerMid, target.folderId)
            )
            is ExploreLinkTarget.BiliCollection -> ExploreSearchResult.BilibiliPlaylist(
                fetchLinkedBiliCollection(target.ownerMid, target.seasonId)
            )
            is ExploreLinkTarget.BiliShortLink -> resolveExploreLinkTarget(
                resolveBiliShortLink(target.url)
            )
            is ExploreLinkTarget.YouTubeVideo -> ExploreSearchResult.Song(
                fetchLinkedYouTubeVideo(target)
            )
            is ExploreLinkTarget.YouTubePlaylist -> ExploreSearchResult.YouTubePlaylist(
                fetchLinkedYouTubePlaylist(target.playlistId)
            )
            is ExploreLinkTarget.Unsupported -> ExploreSearchResult.Notice(
                title = app.getString(CoreCommonR.string.explore_link_unsupported_title),
                message = app.getString(
                    CoreCommonR.string.explore_link_unsupported_message,
                    target.platform,
                    target.type
                )
            )
        }
    }

    private suspend fun resolveBiliShortLink(url: String): ExploreLinkTarget {
        val finalUrl = expandExploreRedirectUrl(url, AppContainer.sharedOkHttpClient)
        return recognizeExploreLink(finalUrl)
            ?.takeIf { it !is ExploreLinkTarget.BiliShortLink }
            ?: error(app.getString(CoreCommonR.string.explore_link_invalid))
    }

    private suspend fun resolveNeteaseShortLink(url: String): ExploreLinkTarget {
        val finalUrl = expandExploreRedirectUrl(url, AppContainer.sharedOkHttpClient)
        return recognizeExploreLink(finalUrl)
            ?.takeIf { it !is ExploreLinkTarget.NeteaseShortLink }
            ?: error(app.getString(CoreCommonR.string.explore_link_invalid))
    }

    private fun fetchLinkedNeteaseSong(songId: Long): SongItem {
        val raw = neteaseClient.getSongDetail(listOf(songId))
        return parseNeteaseSongDetail(raw) ?: SongItem(
            id = songId,
            name = app.getString(CoreCommonR.string.explore_link_netease_song_fallback, songId),
            artist = "",
            album = "",
            albumId = 0L,
            durationMs = 0L,
            coverUrl = null,
            mediaUri = "https://music.163.com/#/song?id=$songId",
            channelId = "netease",
            audioId = songId.toString()
        )
    }

    private fun fetchLinkedNeteasePlaylist(playlistId: Long): PlaylistSummary {
        return runCatching {
            parseLinkedNeteasePlaylist(
                raw = neteaseClient.getPlaylistDetail(playlistId),
                fallbackId = playlistId
            )
        }.logFallback(TAG) { "linked NetEase playlist metadata failed: id=$playlistId" }.getOrElse {
            PlaylistSummary(
                id = playlistId,
                name = app.getString(CoreCommonR.string.explore_link_netease_playlist_fallback, playlistId),
                picUrl = "",
                playCount = 0L,
                trackCount = 0
            )
        }
    }

    private fun fetchLinkedNeteaseArtist(artistId: Long): NeteaseSearchArtistResult {
        return runCatching {
            parseLinkedNeteaseArtist(
                raw = neteaseClient.getArtistDetail(artistId),
                fallbackId = artistId,
                fallbackName = app.getString(CoreCommonR.string.explore_link_netease_artist_fallback, artistId)
            )
        }.logFallback(TAG) { "linked NetEase artist metadata failed: id=$artistId" }.getOrElse {
            NeteaseSearchArtistResult(
                artist = NeteaseArtistSummary(
                    id = artistId,
                    name = app.getString(CoreCommonR.string.explore_link_netease_artist_fallback, artistId)
                ),
                picUrl = null,
                musicSize = 0,
                albumSize = 0
            )
        }
    }

    private suspend fun fetchLinkedBiliVideo(
        target: ExploreLinkTarget.BiliVideo
    ): ExploreSearchResult {
        val info = target.bvid
            ?.let { biliClient.getVideoBasicInfoByBvid(it) }
            ?: target.avid
                ?.let { biliClient.getVideoBasicInfoByAvid(it) }
            ?: error(app.getString(CoreCommonR.string.explore_link_invalid))
        val collectionTarget = info.toExploreLinkCollectionTarget(target)
        if (collectionTarget != null) {
            return ExploreSearchResult.BilibiliPlaylist(
                fetchLinkedBiliCollection(
                    ownerMid = collectionTarget.ownerMid,
                    seasonId = collectionTarget.seasonId
                )
            )
        }
        return ExploreSearchResult.Song(info.toExploreLinkSong(target))
    }

    private suspend fun fetchLinkedBiliFavoriteFolder(mediaId: Long): BiliPlaylist {
        val folder = biliClient.getFavFolderInfo(mediaId)
        return folder.toExploreBiliPlaylist(BiliPlaylistKind.CREATED_FAVORITE)
    }

    private suspend fun fetchLinkedBiliFavoriteFolder(
        ownerMid: Long,
        folderId: Long
    ): BiliPlaylist {
        val created = biliClient.getUserCreatedFavFolders(ownerMid)
        created.firstOrNull { it.fid == folderId || it.mediaId == folderId }?.let { folder ->
            return hydrateLinkedBiliFolder(folder, BiliPlaylistKind.CREATED_FAVORITE)
        }

        val collected = runCatching {
            biliClient.getUserCollectedFavFolders(ownerMid)
        }.logFallback(TAG) { "linked Bilibili collected folders failed: mid=$ownerMid" }.getOrDefault(emptyList())
        collected.firstOrNull { it.fid == folderId || it.mediaId == folderId }?.let { folder ->
            return hydrateLinkedBiliFolder(folder, BiliPlaylistKind.COLLECTED_FAVORITE)
        }
        error(app.getString(CoreCommonR.string.explore_link_invalid))
    }

    private suspend fun hydrateLinkedBiliFolder(
        folder: FavFolder,
        fallbackKind: BiliPlaylistKind
    ): BiliPlaylist {
        if (folder.itemType == BILI_RESOURCE_TYPE_COLLECTION) {
            return fetchLinkedBiliCollection(folder.mid, folder.mediaId)
        }
        val detail = runCatching {
            biliClient.getFavFolderInfo(folder.mediaId)
        }.logFallback(TAG) { "linked Bilibili folder detail failed: mediaId=${folder.mediaId}" }.getOrDefault(folder)
        return detail.toExploreBiliPlaylist(fallbackKind)
    }

    private suspend fun fetchLinkedBiliCollection(
        ownerMid: Long,
        seasonId: Long
    ): BiliPlaylist {
        val page = biliClient.getCollectionArchives(
            mid = ownerMid,
            seasonId = seasonId,
            page = 1
        )
        val meta = page.meta
        return BiliPlaylist(
            mediaId = meta.seasonId.takeIf { it > 0L } ?: seasonId,
            fid = 0L,
            mid = meta.mid.takeIf { it > 0L } ?: ownerMid,
            title = meta.title.ifBlank {
                app.getString(CoreCommonR.string.explore_link_bili_playlist_fallback, seasonId)
            },
            count = meta.total,
            coverUrl = meta.coverUrl,
            kind = BiliPlaylistKind.COLLECTION
        )
    }

    private fun FavFolder.toExploreBiliPlaylist(
        fallbackKind: BiliPlaylistKind
    ): BiliPlaylist {
        val resolvedKind = if (itemType == BILI_RESOURCE_TYPE_COLLECTION) {
            BiliPlaylistKind.COLLECTION
        } else {
            fallbackKind
        }
        return BiliPlaylist(
            mediaId = mediaId,
            fid = fid,
            mid = mid,
            title = title.ifBlank {
                app.getString(CoreCommonR.string.explore_link_bili_playlist_fallback, mediaId)
            },
            count = count,
            coverUrl = coverUrl.replaceFirst("http://", "https://"),
            kind = resolvedKind,
            subtitle = upperName
        )
    }

    private suspend fun fetchLinkedYouTubeVideo(target: ExploreLinkTarget.YouTubeVideo): SongItem {
        val matched = runCatching {
            AppContainer.youtubeMusicClient.search(target.videoId, limit = 5)
                .firstOrNull { it.videoId == target.videoId }
        }.logFallback(TAG) { "linked YouTube video search failed: videoId=${target.videoId}" }.getOrNull()
        if (matched != null) {
            val matchedSong = matched.toSongItem(app)
            return matchedSong.copy(
                coverUrl = matchedSong.coverUrl ?: youtubeMusicThumbnailUrl(matched.videoId),
                originalCoverUrl = matchedSong.originalCoverUrl
                    ?: youtubeMusicThumbnailUrl(matched.videoId),
                mediaUri = buildYouTubeMusicMediaUri(
                    videoId = matched.videoId,
                    playlistId = target.playlistId
                ),
                playlistContextId = target.playlistId
            )
        }

        val metadata = runCatching {
            AppContainer.youtubeMusicClient.getVideoMetadata(target.videoId)
        }.logFallback(TAG) { "linked YouTube video metadata failed: videoId=${target.videoId}" }.getOrNull()
        val displayAlbum = app.getString(CoreCommonR.string.youtube_search_type_video)
        val displayName = metadata?.title.orEmpty().ifBlank {
            app.getString(CoreCommonR.string.explore_link_youtube_video_fallback, target.videoId)
        }
        val displayArtist = metadata?.authorName.orEmpty().ifBlank { "YouTube" }
        val coverUrl = metadata?.thumbnailUrl.orEmpty().ifBlank {
            youtubeMusicThumbnailUrl(target.videoId)
        }
        return SongItem(
            id = stableYouTubeMusicId(target.videoId),
            name = displayName,
            artist = displayArtist,
            album = displayAlbum,
            albumId = stableYouTubeMusicId("${target.videoId}|$displayAlbum"),
            durationMs = 0L,
            coverUrl = coverUrl,
            mediaUri = buildYouTubeMusicMediaUri(
                videoId = target.videoId,
                playlistId = target.playlistId
            ),
            originalName = displayName,
            originalArtist = displayArtist,
            originalCoverUrl = coverUrl,
            channelId = "youtubeMusic",
            audioId = target.videoId,
            playlistContextId = target.playlistId
        )
    }

    private suspend fun fetchLinkedYouTubePlaylist(playlistId: String): YouTubeMusicPlaylist {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        return runCatching {
            val detail = AppContainer.youtubeMusicClient.getPlaylistDetailPreview(browseId)
            YouTubeMusicPlaylist(
                browseId = detail.browseId.ifBlank { browseId },
                playlistId = detail.playlistId.ifBlank { playlistId.removePrefix("VL") },
                title = detail.title.ifBlank {
                    app.getString(CoreCommonR.string.explore_link_youtube_playlist_fallback, playlistId)
                },
                subtitle = detail.subtitle,
                coverUrl = detail.coverUrl,
                trackCount = detail.trackCount ?: detail.tracks.size
            )
        }.logFallback(TAG) { "linked YouTube playlist metadata failed: browseId=$browseId" }.getOrElse {
            YouTubeMusicPlaylist(
                browseId = browseId,
                playlistId = playlistId.removePrefix("VL"),
                title = app.getString(CoreCommonR.string.explore_link_youtube_playlist_fallback, playlistId),
                subtitle = "",
                coverUrl = "",
                trackCount = 0
            )
        }
    }

    private fun parseLinkedNeteasePlaylist(
        raw: String,
        fallbackId: Long
    ): PlaylistSummary {
        val root = JSONObject(raw)
        val playlist = root.optJSONObject("playlist")
            ?: return PlaylistSummary(
                id = fallbackId,
                name = app.getString(CoreCommonR.string.explore_link_netease_playlist_fallback, fallbackId),
                picUrl = "",
                playCount = 0L,
                trackCount = 0
            )
        return PlaylistSummary(
            id = playlist.optLong("id", fallbackId),
            name = playlist.optString(
                "name",
                app.getString(CoreCommonR.string.explore_link_netease_playlist_fallback, fallbackId)
            ),
            picUrl = playlist.optString("coverImgUrl", "")
                .replaceFirst("http://", "https://"),
            playCount = playlist.optLong("playCount", 0L),
            trackCount = playlist.optInt("trackCount", 0)
        )
    }

    private suspend fun fetchNeteaseSearchPage(
        keyword: String,
        matchQuery: String,
        page: Int,
        type: NeteaseExploreSearchType
    ): ExploreSearchFetchResult {
        val offset = (page - 1).coerceAtLeast(0) * NETEASE_SEARCH_PAGE_SIZE
        val words = modSearchWords.of("netease", keyword, page)
        val raw = withContext(Dispatchers.IO) {
            neteaseClient.searchSongs(
                keyword = words,
                limit = NETEASE_SEARCH_PAGE_SIZE,
                offset = offset,
                type = type.apiType,
                usePersistedCookies = true
            )
        }
        val parsed = parseNeteaseSearchResults(raw, type)
        val items = if (type == NeteaseExploreSearchType.SONG) {
            rankExploreSongSearchResults(if (words == keyword) matchQuery else words, parsed.items.mapNotNull {
                (it as? ExploreSearchResult.Song)?.song
            }).map { ExploreSearchResult.Song(it) }
        } else {
            parsed.items
        }
        return ExploreSearchFetchResult(
            items = items,
            page = page,
            hasMore = hasMoreExploreSearchResults(
                totalCount = parsed.totalCount,
                loadedCount = offset + parsed.items.size,
                pageItemCount = parsed.items.size,
                pageSize = NETEASE_SEARCH_PAGE_SIZE
            )
        ).adjustedByMods("netease", keyword)
    }

    private suspend fun fetchPodcastSearchPage(
        keyword: String,
        page: Int
    ): ExploreSearchFetchResult {
        val offset = (page - 1).coerceAtLeast(0) * NETEASE_SEARCH_PAGE_SIZE
        val words = modSearchWords.of("netease", keyword, page)
        val raw = withContext(Dispatchers.IO) {
            neteaseClient.searchSongs(
                keyword = words,
                limit = NETEASE_SEARCH_PAGE_SIZE,
                offset = offset,
                type = NETEASE_PODCAST_SEARCH_API_TYPE,
                usePersistedCookies = true
            )
        }
        val parsed = NeteasePodcastMapping.radios(raw, offset)
        return ExploreSearchFetchResult(
            items = parsed.items.map(ExploreSearchResult::PodcastRadio),
            page = page,
            hasMore = parsed.hasMore
        ).adjustedByMods("netease", keyword)
    }

    suspend fun getVideoInfoByAvid(avid: Long): VideoBasicInfo {
        return withContext(Dispatchers.IO) {
            biliClient.getVideoBasicInfoByAvid(avid)
        }
    }

    /**
     * 将 Bilibili 视频的分P转换为通用的 SongItem
     * @param page 分P信息
     * @param basicInfo 视频的基本信息
     * @param coverUrl 视频封面
     * @return 转换后的 SongItem
     */
    fun toSongItem(page: VideoPage, basicInfo: VideoBasicInfo, coverUrl: String): SongItem {
        return buildBiliPartSong(page, basicInfo, coverUrl)
    }

    private suspend fun fetchYouTubeSearchPage(
        keyword: String,
        matchQuery: String,
        type: YouTubeExploreSearchType,
        page: Int,
        cursor: YouTubeMusicSearchCursor? = null
    ): ExploreSearchFetchResult = withContext(Dispatchers.IO) {
        val client = AppContainer.youtubeMusicClient
        val words = modSearchWords.of("youtube", keyword, page)
        fun <T> YouTubeMusicSearchPage<T>.asExplorePage(items: List<ExploreSearchResult>) =
            ExploreSearchFetchResult(items, page, next != null, next)

        when (type) {
            YouTubeExploreSearchType.SONG,
            YouTubeExploreSearchType.VIDEO -> {
                val response = client.searchPage(words, requireNotNull(type.filter), cursor)
                val songs = rankExploreSongSearchResults(if (words == keyword) matchQuery else words, response.items.map { it.toSongItem(app) })
                response.asExplorePage(songs.map(ExploreSearchResult::Song)).adjustedByMods("youtube", keyword)
            }
            YouTubeExploreSearchType.ALBUM,
            YouTubeExploreSearchType.FEATURED_PLAYLIST,
            YouTubeExploreSearchType.COMMUNITY_PLAYLIST -> {
                val response = client.searchCollectionsPage(words, requireNotNull(type.filter), cursor)
                response.asExplorePage(response.items.mapNotNull { it.toCreatorPlaylist() }.map(ExploreSearchResult::YouTubePlaylist))
            }
            YouTubeExploreSearchType.CREATOR -> {
                val response = client.searchCreatorsPage(words, cursor)
                response.asExplorePage(response.items.map(ExploreSearchResult::YouTubeCreator))
            }
        }
    }

    private fun searchYouTubeMusic(keyword: String, matchQuery: String, requestVersion: Long) {
        if (!youtubeEnabled) return
        AppContainer.youTubeWarmUp.onSearch()
        val searchType = uiState.value.selectedYouTubeMusicSearchType
        searchJob = viewModelScope.launch {
            try {
                val result = fetchYouTubeSearchPage(keyword, matchQuery, searchType, page = 1)
                NPLogger.d(TAG, "search YouTube success: request=$requestVersion, type=$searchType, count=${result.items.size}, hasMore=${result.hasMore}")
                updateSearchStateIfCurrent(requestVersion, SearchSource.YOUTUBE_MUSIC) {
                    nextYouTubeSearchCursor = result.nextYouTubeCursor
                    it.copy(
                        searching = false,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchResults = result.songs,
                        searchItems = result.items,
                        searchPage = result.page,
                        searchHasMore = result.hasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(TAG, "search YouTube failed: request=$requestVersion, type=$searchType, keyword=$keyword", e)
                updateSearchStateIfCurrent(requestVersion, SearchSource.YOUTUBE_MUSIC) {
                    it.copy(searching = false, searchError = searchErrorMessage(SearchSource.YOUTUBE_MUSIC, e))
                }
            }
        }
    }

    /** 加载 YouTube Music 歌单列表 */
    fun loadYtMusicPlaylists() {
        if (!youtubeEnabled) return
        if (ytMusicPlaylistsJob?.isActive == true) {
            ytMusicPlaylistsPending = true
            NPLogger.d(TAG, "loadYtMusicPlaylists coalesced while loading")
            return
        }
        ytMusicPlaylistsPending = false
        uiState.value = uiState.value.copy(ytMusicPlaylistsLoading = true, ytMusicPlaylistsError = null)
        NPLogger.d(TAG, "loadYtMusicPlaylists start")
        ytMusicPlaylistsJob = viewModelScope.launch {
            try {
                val library = withContext(Dispatchers.IO) {
                    AppContainer.youtubeMusicClient.getExplorePlaylists()
                }
                val playlists = library.map { pl ->
                    YouTubeMusicPlaylist(
                        browseId = pl.browseId,
                        playlistId = pl.playlistId,
                        title = pl.title,
                        subtitle = pl.subtitle,
                        coverUrl = pl.coverUrl,
                        trackCount = pl.trackCount ?: 0
                    )
                }
                NPLogger.d(TAG, "loadYtMusicPlaylists success: count=${playlists.size}")
                uiState.value = uiState.value.copy(
                    ytMusicPlaylistsLoading = false,
                    ytMusicPlaylists = playlists,
                    ytMusicPlaylistsError = null
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                NPLogger.e(TAG, "loadYtMusicPlaylists failed", e)
                uiState.value = uiState.value.copy(
                    ytMusicPlaylistsLoading = false,
                    ytMusicPlaylistsError = failureReason(e),
                    ytMusicSignInHelps = youTubeSignInHelps(e, AppContainer.youtubeAuthRepo.getAuthOnce())
                )
            } finally {
                val completedJob = coroutineContext[Job]
                if (ytMusicPlaylistsJob === completedJob) {
                    ytMusicPlaylistsJob = null
                    if (ytMusicPlaylistsPending && youtubeEnabled) {
                        ytMusicPlaylistsPending = false
                        loadYtMusicPlaylists()
                    }
                }
            }
        }
    }

    private fun disableYouTubeSource() {
        if (uiState.value.selectedSearchSource == SearchSource.YOUTUBE_MUSIC) {
            searchJob?.cancel()
            searchMoreJob?.cancel()
            invalidateSearchRequest()
        }
        ytMusicPlaylistsJob?.cancel()
        ytMusicPlaylistsJob = null
        ytMusicPlaylistsPending = false
        uiState.value = uiState.value.withYouTubeDisabled()
    }

    private fun searchErrorMessage(source: SearchSource, error: Exception): UiText {
        val reason = failureReason(error)
        return when (source) {
            SearchSource.NETEASE, SearchSource.NETEASE_PODCAST -> feedbackText(CoreCommonR.string.error_netease_search, reason)
            SearchSource.BILIBILI -> feedbackText(CoreCommonR.string.error_bilibili_search, reason)
            SearchSource.YOUTUBE_MUSIC -> feedbackText(CoreCommonR.string.error_youtube_search, reason)
            SearchSource.MUSIC_SERVER, is SearchSource.Mod -> feedbackText(CoreCommonR.string.server_action_failed)
            SearchSource.LINK_RECOGNITION -> feedbackText(CoreCommonR.string.error_link_recognition, reason)
        }
    }
}

internal fun parseExploreHighQualityPlaylists(raw: String): List<PlaylistSummary> {
    val result = mutableListOf<PlaylistSummary>()
    val root = JSONObject(raw)
    val code = root.optInt("code", -1)
    if (code != 200) {
        NPLogger.w(TAG, "parsePlaylists unexpected code=$code")
        return emptyList()
    }
    val arr = root.optJSONArray("playlists") ?: return emptyList()
    for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        result.add(PlaylistSummary(
            id = obj.optLong("id"),
            name = obj.optString("name"),
            picUrl = obj.optString("coverImgUrl").replace("http://", "https://"),
            playCount = obj.optLong("playCount"),
            trackCount = obj.optInt("trackCount")
        ))
    }
    return result
}

internal fun parseLinkedNeteaseArtist(
    raw: String,
    fallbackId: Long,
    fallbackName: String
): NeteaseSearchArtistResult {
    val root = JSONObject(raw)
    val artist = root.optJSONObject("data")?.optJSONObject("artist")
        ?: root.optJSONObject("artist")
    if (artist == null) {
        return NeteaseSearchArtistResult(
            artist = NeteaseArtistSummary(id = fallbackId, name = fallbackName),
            picUrl = null,
            musicSize = 0,
            albumSize = 0
        )
    }
    return NeteaseSearchArtistResult(
        artist = NeteaseArtistSummary(
            id = artist.optLong("id", fallbackId),
            name = artist.optString("name", fallbackName).ifBlank { fallbackName }
        ),
        picUrl = artist.linkedNeteaseArtistPicUrl(),
        musicSize = artist.optInt("musicSize", 0),
        albumSize = artist.optInt("albumSize", 0)
    )
}

private fun JSONObject.linkedNeteaseArtistPicUrl(): String? {
    return optString("cover", "")
        .ifBlank { optString("picUrl", "") }
        .ifBlank { optString("avatar", "") }
        .ifBlank { optString("img1v1Url", "") }
        .replaceFirst("http://", "https://")
        .takeIf { it.isNotBlank() }
}

internal suspend fun BiliClient.fetchExplorePage(
    keyword: String,
    matchQuery: String,
    page: Int,
    type: BilibiliExploreSearchType
): ExploreSearchFetchResult {
    return when (type) {
        BilibiliExploreSearchType.SONG -> searchMusicVideos(keyword, page).toExplorePage(matchQuery)
        BilibiliExploreSearchType.VIDEO -> searchVideos(keyword, page).toExplorePage()
        BilibiliExploreSearchType.CREATOR -> {
            val results = searchUploaders(keyword, page)
            val items = results.items.distinctBy { it.mid }.map {
                ExploreSearchResult.BilibiliCreator(BiliUploaderSummary(it.mid, it.name, it.faceUrl))
            }
            ExploreSearchFetchResult(
                items = items,
                page = results.page,
                hasMore = results.page < results.numPages && items.isNotEmpty()
            )
        }
    }
}

private fun SearchVideoPage.toExplorePage(rankBy: String? = null): ExploreSearchFetchResult {
    val distinctItems = items.distinctBy { it.aid }
    val songs = distinctItems.map { it.toSongItem() }
    val metaByAid = distinctItems.associate { item ->
        item.aid to BiliSearchVideoMeta(
            titleHtml = item.titleHtml,
            playCount = item.play,
            danmakuCount = item.danmaku
        )
    }
    val ordered = if (rankBy == null) songs else rankExploreSongSearchResults(rankBy, songs)
    return ExploreSearchFetchResult(
        items = ordered.map { song ->
            ExploreSearchResult.Song(song = song, biliMeta = metaByAid[song.id])
        },
        page = page,
        hasMore = page < numPages && songs.isNotEmpty()
    )
}

/** Bilibili 搜索结果到通用 SongItem 的转换器 */
private fun SearchVideoItem.toSongItem(): SongItem {
    return SongItem(
        id = this.aid, // 使用 avid 作为唯一ID
        name = this.titlePlain,
        artist = this.author,
        album = buildBiliSongAlbum(bvid = this.bvid), // 标记来源
        albumId = 0L,
        durationMs = this.durationSec * 1000L,
        coverUrl = this.coverUrl,
        channelId = "bilibili",
        audioId = this.aid.toString()
    )
}

private fun VideoBasicInfo.toSongItem(): SongItem {
    return SongItem(
        id = aid,
        name = title,
        artist = ownerName,
        album = buildBiliSongAlbum(bvid = bvid),
        albumId = 0L,
        durationMs = durationSec * 1000L,
        coverUrl = coverUrl,
        channelId = "bilibili",
        audioId = aid.toString()
    )
}

internal fun VideoBasicInfo.toExploreLinkSong(
    target: ExploreLinkTarget.BiliVideo
): SongItem {
    val selectedPage = target.cid
        ?.let { cid -> pages.firstOrNull { page -> page.cid == cid } }
        ?: target.page?.let { pageNumber ->
            pages.firstOrNull { page -> page.page == pageNumber }
        }
    return selectedPage?.let { page ->
        toSongItem().copy(
            album = buildBiliSongAlbum(cid = page.cid, bvid = bvid),
            durationMs = page.durationSec * 1_000L,
            subAudioId = page.cid.toString()
        )
    } ?: toSongItem()
}

internal fun VideoBasicInfo.toExploreLinkCollectionTarget(
    target: ExploreLinkTarget.BiliVideo
): ExploreLinkTarget.BiliCollection? {
    if (!target.isCollectionShare) return null
    val seasonId = target.seasonId ?: ugcSeason?.id ?: return null
    val collectionOwnerMid = collectionOwnerMid() ?: return null
    return ExploreLinkTarget.BiliCollection(
        ownerMid = collectionOwnerMid,
        seasonId = seasonId
    )
}

private fun VideoBasicInfo.collectionOwnerMid(): Long? {
    val seasonMid = ugcSeason?.mid ?: 0L
    return when {
        seasonMid > 0L -> seasonMid
        ownerMid > 0L -> ownerMid
        else -> null
    }
}

internal fun YouTubeMusicSearchResult.toSongItem(app: Context): SongItem {
    val displayArtist = artist.ifBlank { "YouTube" }
    val displayAlbum = album.ifBlank {
        when (type) {
            YouTubeMusicSearchResultType.Song -> app.getString(CoreCommonR.string.youtube_search_type_song)
            YouTubeMusicSearchResultType.Video -> app.getString(CoreCommonR.string.youtube_search_type_video)
        }
    }
    return SongItem(
        youtubeContentLabel = contentLabel,
        id = stableYouTubeMusicId(videoId),
        name = title,
        artist = displayArtist,
        album = displayAlbum,
        albumId = stableYouTubeMusicId("$videoId|$displayAlbum"),
        durationMs = durationMs,
        coverUrl = coverUrl.ifBlank { youtubeMusicThumbnailUrl(videoId) },
        mediaUri = buildYouTubeMusicMediaUri(videoId),
        originalName = title,
        originalArtist = displayArtist,
        originalCoverUrl = coverUrl.ifBlank { youtubeMusicThumbnailUrl(videoId) },
        channelId = "youtubeMusic",
        audioId = videoId
    )
}
