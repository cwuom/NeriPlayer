package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModSongPage
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.i18n.UiText

internal sealed interface ModBrowseRequest {
    data class Explore(val modId: String) : ModBrowseRequest
    data class Search(val sourceId: String, val query: String) : ModBrowseRequest
    data class Playlists(val modId: String) : ModBrowseRequest
    data class Songs(val playlist: ModPlaylist) : ModBrowseRequest
    /** 账号里收藏的专辑或者关注的歌手 */
    data class Saved(val modId: String, val kind: ModTargetKind) : ModBrowseRequest
}

/** 歌单列表和打开着的歌单 */
private fun ModBrowseRequest?.showsPlaylistsOf(modId: String): Boolean =
    this == ModBrowseRequest.Playlists(modId) || this is ModBrowseRequest.Songs && playlist.modId == modId

internal data class ModBrowseState(
    val request: ModBrowseRequest? = null,
    val sections: List<ModExploreSection> = emptyList(),
    val playlists: List<ModPlaylist> = emptyList(),
    val songs: List<SongItem> = emptyList(),
    val targets: List<ModTarget> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: UiText? = null
) {
    val hasContent: Boolean get() = sections.isNotEmpty() || playlists.isNotEmpty() || songs.isNotEmpty() || targets.isNotEmpty()
}

/** 浏览一个模组音源：探索、搜索、歌单列表和歌单内容共用同一套翻页与出错处理 */
internal class ModBrowseViewModel(
    private val catalog: ModCatalog = AppContainer.mods.catalog, private val lists: ModLists = AppContainer.mods.lists,
    edited: Flow<String> = AppContainer.mods.editedPlaylists,
    private val collections: ModCollections = AppContainer.mods.sources.collections
) : ViewModel() {
    private val mutableState = MutableStateFlow(ModBrowseState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var requestedPage = 1
    private val searchWords = ModSearchWords(lists::query)

    /** 来源给过的歌，被模组拿掉的也算 */
    private val found = HashSet<String?>()

    init {
        viewModelScope.launch {
            edited.collect { modId -> if (state.value.request.showsPlaylistsOf(modId)) refresh() }
        }
    }

    fun show(request: ModBrowseRequest?) {
        if (request == state.value.request) return
        job?.cancel()
        mutableState.value = ModBrowseState(request)
        if (request != null) load(request, page = 1)
    }

    fun refresh() {
        state.value.request?.let { load(it, page = 1) }
    }

    /** 重试没取到的那一页。刷新时失败的是第一页，不能接着往后翻 */
    fun retry() {
        state.value.request?.let { load(it, requestedPage) }
    }

    fun loadMore() {
        val current = state.value
        if (current.hasMore && !current.loading && current.error == null) current.request?.let { load(it, current.page + 1) }
    }

    private fun load(request: ModBrowseRequest, page: Int) {
        job?.cancel()
        requestedPage = page
        mutableState.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                val loaded = fetch(request, page)
                mutableState.value = loaded.copy(request = request, page = page)
            } catch (error: IOException) {
                NPLogger.w("ModBrowse", "mod source request failed: page=$page, request=$request", error)
                mutableState.update { it.copy(loading = false, error = modFailureText(error, CoreCommonR.string.mod_browse_failed)) }
            }
        }
    }

    private suspend fun fetch(request: ModBrowseRequest, page: Int): ModBrowseState = when (request) {
        is ModBrowseRequest.Explore -> ModBrowseState(sections = catalog.explore(request.modId))
        is ModBrowseRequest.Playlists -> ModBrowseState(playlists = catalog.playlists(request.modId))
        is ModBrowseRequest.Search -> search(request.sourceId, request.query, page)
        is ModBrowseRequest.Songs -> songs(page, catalog.playlistSongs(request.playlist, page))
        is ModBrowseRequest.Saved -> saved(request, page)
    }

    private suspend fun saved(request: ModBrowseRequest.Saved, page: Int): ModBrowseState {
        val albums = request.kind == ModTargetKind.Album
        val loaded = if (albums) collections.albums(request.modId, page) else collections.artists(request.modId, page)
        val shown = if (page == 1) emptyList() else state.value.targets
        val all = (shown + loaded.items).distinctBy(ModTarget::id)
        return ModBrowseState(targets = all, hasMore = loaded.hasMore && all.size > shown.size)
    }

    /** 和搜索内置平台一样，模组可以改关键词、整理结果 */
    private suspend fun search(sourceId: String, query: String, page: Int): ModBrowseState {
        val loaded = catalog.search(sourceId, searchWords.of(sourceId, query, page), page)
        return songs(page, loaded, lists.search(sourceId, query, loaded.songs))
    }

    private fun songs(page: Int, loaded: ModSongPage, kept: List<SongItem> = loaded.songs): ModBrowseState {
        if (page == 1) found.clear()
        // 有的来源翻到头以后会一直重复最后一页，没有新歌就停下。一整页都被模组拿掉时后面可能还有，不能停
        val fresh = loaded.songs.count { found.add(it.audioId) } > 0
        val shown = if (page == 1) emptyList() else state.value.songs
        return ModBrowseState(songs = (shown + kept).distinctBy(SongItem::audioId), hasMore = loaded.hasMore && fresh)
    }
}
