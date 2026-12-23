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
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModPage
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModSongPage
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.i18n.UiText

internal sealed interface ModBrowseRequest {
    /** [tag] 是选中的分类，没选时为空 */
    data class Explore(val modId: String, val tag: String? = null) : ModBrowseRequest
    /** [kind] 为空时搜歌 */
    data class Search(val sourceId: String, val query: String, val kind: ModListKind? = null) : ModBrowseRequest
    data class Playlists(val modId: String) : ModBrowseRequest
    data class Songs(val playlist: ModPlaylist) : ModBrowseRequest
    data class Album(val album: ModAlbum) : ModBrowseRequest
    data class ArtistTab(val artist: ModArtist, val tab: ModListKind) : ModBrowseRequest
    /** 探索页或首页的一个分区完整的内容 */
    data class Section(val modId: String, val section: ModExploreSection) : ModBrowseRequest
    /** 账号里收藏的专辑或者关注的歌手 */
    data class Saved(val modId: String, val kind: ModTargetKind) : ModBrowseRequest
}

/** 歌单列表和打开着的歌单 */
private fun ModBrowseRequest?.showsPlaylistsOf(modId: String): Boolean =
    this == ModBrowseRequest.Playlists(modId) || this is ModBrowseRequest.Songs && playlist.modId == modId

/** [playlist] 和 [album] 是打开着的那一个，脚本给了更完整的标题和简介时用新的 */
internal data class ModBrowseState(
    val request: ModBrowseRequest? = null,
    val sections: List<ModExploreSection> = emptyList(),
    val items: ModItems = ModItems(),
    val targets: List<ModTarget> = emptyList(),
    val playlist: ModPlaylist? = null,
    val album: ModAlbum? = null,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: UiText? = null
) {
    val playlists: List<ModPlaylist> get() = items.playlists
    val songs: List<SongItem> get() = items.songs
    val hasContent: Boolean get() = sections.isNotEmpty() || !items.isEmpty || targets.isNotEmpty()

    /** 一个分类只给一种内容、翻页接着给的时候，整页就是它，竖着排开 */
    val onlySection: ModExploreSection?
        get() = sections.singleOrNull()?.takeIf { !it.more && (hasMore || page > 1 || (request as? ModBrowseRequest.Explore)?.tag != null) }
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
    private val owner = ModContentOwner()
    private val searchWords = ModSearchWords(lists::query)

    /** 来源给过的内容，被模组拿掉的歌也算 */
    private val found = HashSet<String?>()

    init {
        viewModelScope.launch {
            edited.collect { modId -> if (state.value.request.showsPlaylistsOf(modId)) refresh() }
        }
    }

    /** [from] 见 [moe.ouom.neriplayer.mod.store.InstalledMod.contentOwner]，换了的话同样的请求也要重新取。原来那些可能是另一个账号的，不留着 */
    fun show(request: ModBrowseRequest?, from: String? = null) {
        val moved = owner.moveTo(from)
        if (request == state.value.request && !moved) return
        job?.cancel()
        mutableState.value = ModBrowseState(request)
        if (request != null) load(request, page = 1)
    }

    /** 现在的内容不是 [from] 的，等 [show] 换掉 */
    fun isStale(from: String?): Boolean = owner.differsFrom(from)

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
        is ModBrowseRequest.Explore -> explore(request, page)
        is ModBrowseRequest.Playlists -> ModBrowseState(items = ModItems(playlists = catalog.playlists(request.modId)))
        is ModBrowseRequest.Search -> search(request, page)
        is ModBrowseRequest.Songs -> {
            val loaded = catalog.playlistSongs(state.value.playlist ?: request.playlist, page)
            next(page, loaded.asItems()).copy(playlist = loaded.playlist)
        }
        is ModBrowseRequest.Album -> {
            val loaded = catalog.albumSongs(state.value.album ?: request.album, page)
            next(page, loaded.asItems()).copy(album = loaded.album)
        }
        is ModBrowseRequest.ArtistTab -> next(page, catalog.artistItems(request.artist, request.tab, page))
        is ModBrowseRequest.Section -> next(page, catalog.exploreMore(request.modId, request.section.id, request.section.type, page))
        is ModBrowseRequest.Saved -> saved(request, page)
    }

    private suspend fun explore(request: ModBrowseRequest.Explore, page: Int): ModBrowseState {
        val loaded = catalog.explore(request.modId, request.tag, page)
        val all = (if (page == 1) emptyList() else state.value.sections) + loaded.sections
        val kept = all.distinctBy { it.id }
        // 只有一个分区时后面几页接在它下面。有几个时每个是一排，同一个再给一遍也不会变长
        val single = kept.singleOrNull()?.takeUnless { it.more }
        val fresh = remember(page, loaded.sections.flatMap { if (single == null) listOf(it.id) else it.items.ids + it.id })
        val sections = if (single == null) kept else listOf(single.copy(items = all.map { it.items }.reduce(ModItems::plus)))
        return ModBrowseState(sections = sections, hasMore = loaded.hasMore && fresh)
    }

    private suspend fun saved(request: ModBrowseRequest.Saved, page: Int): ModBrowseState {
        val albums = request.kind == ModTargetKind.Album
        val loaded = if (albums) collections.albums(request.modId, page) else collections.artists(request.modId, page)
        val fresh = remember(page, loaded.items.map(ModTarget::id))
        val shown = if (page == 1) emptyList() else state.value.targets
        return ModBrowseState(targets = (shown + loaded.items).distinctBy(ModTarget::id), hasMore = loaded.hasMore && fresh)
    }

    /** 和搜索内置平台一样，模组可以改关键词、整理结果。只有歌曲会经过它们 */
    private suspend fun search(request: ModBrowseRequest.Search, page: Int): ModBrowseState {
        val (sourceId, query, kind) = request
        val loaded = catalog.search(sourceId, searchWords.of(sourceId, query, page), page, kind)
        if (loaded.songs.isEmpty()) return next(page, loaded)
        return next(page, loaded, loaded.items.copy(songs = lists.search(sourceId, query, loaded.songs)))
    }

    private fun next(page: Int, loaded: ModPage, kept: ModItems = loaded.items): ModBrowseState {
        val fresh = remember(page, loaded.items.ids)
        val shown = if (page == 1) ModItems() else state.value.items
        return ModBrowseState(items = shown + kept, hasMore = loaded.hasMore && fresh)
    }

    /** 有的来源翻到头以后会一直重复最后一页，没有新内容就停下。一整页都被模组拿掉时后面可能还有，不能停 */
    private fun remember(page: Int, ids: List<String?>): Boolean {
        if (page == 1) found.clear()
        return ids.count(found::add) > 0
    }

    private fun ModSongPage.asItems() = ModPage(ModItems(songs), hasMore)
}
