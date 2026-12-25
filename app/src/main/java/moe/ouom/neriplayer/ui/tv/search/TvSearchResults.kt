package moe.ouom.neriplayer.ui.tv.search

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.viewmodel.tab.BilibiliExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType

/** 一条搜索结果：能直接播放的歌，或者能点进去的歌单、专辑、歌手 */
internal sealed interface TvSearchResult {
    val key: String

    class Song(override val key: String, val song: SongItem, val index: Int) : TvSearchResult
    class Collection(override val key: String, val collection: TvCollection, val subtitle: String?) : TvSearchResult
}

@Immutable
internal class TvSearchState(
    val results: List<TvSearchResult> = emptyList(),
    val songs: List<SongItem> = emptyList(),
    val searching: Boolean = false,
    val error: UiText? = null,
    val more: TvMore = TvMore(available = false, loading = false, load = {}),
    val offline: Boolean = false
)

/** 平台搜到的内容；电视上还没有页面能打开的那几种不列出来 */
internal fun tvSearchResults(items: List<ExploreSearchResult>, songs: List<SongItem>): List<TvSearchResult> {
    val positions = HashMap<String, Int>(songs.size * 2)
    songs.forEachIndexed { index, song -> positions.putIfAbsent(song.stableKey(), index) }
    return items.mapNotNull { item ->
        when (item) {
            is ExploreSearchResult.Song -> positions[item.song.stableKey()]?.let { TvSearchResult.Song(item.stableKey, item.song, it) }
            is ExploreSearchResult.Playlist -> found(item, TvCollection.Netease(item.playlist))
            is ExploreSearchResult.YouTubePlaylist -> found(item, TvCollection.YouTube(item.playlist), item.playlist.subtitle)
            is ExploreSearchResult.BilibiliPlaylist -> found(item, TvCollection.Bili(item.playlist), item.playlist.subtitle)
            is ExploreSearchResult.BilibiliCreator -> found(item, TvCollection.BiliUploader(item.creator))
            is ExploreSearchResult.Artist -> found(item, TvCollection.NeteaseArtist(item.result.artist, item.result.picUrl))
            is ExploreSearchResult.ModCollection -> modCollection(item)
            is ExploreSearchResult.YouTubeCreator, is ExploreSearchResult.Notice -> null
        }
    }.distinctBy { it.key }
}

private fun found(item: ExploreSearchResult, collection: TvCollection, subtitle: String? = null) =
    TvSearchResult.Collection(item.stableKey, collection, subtitle?.ifBlank { null })

private fun modCollection(item: ExploreSearchResult.ModCollection): TvSearchResult? = when (item.target.kind) {
    ModTargetKind.Playlist -> found(item, TvCollection.ModList(item.target.toPlaylist()))
    ModTargetKind.Album -> found(item, TvCollection.ModRecord(item.target.toAlbum()), item.target.subtitle)
    else -> null
}

internal fun tvModResults(items: ModItems): List<TvSearchResult> =
    items.songs.mapIndexed { index, song -> TvSearchResult.Song("song#$index", song, index) } +
        items.albums.map { TvSearchResult.Collection("album#${it.id}", TvCollection.ModRecord(it), it.artist.ifBlank { null }) } +
        items.playlists.map { TvSearchResult.Collection("list#${it.id}", TvCollection.ModList(it), it.creator.ifBlank { null }) }

/** 每个来源能搜的种类，名字和手机界面一样 */
@Immutable
internal class TvSearchKind(val key: String, @StringRes val labelRes: Int, val selected: Boolean, val select: () -> Unit)

internal fun tvSearchKinds(source: SearchSource, ui: ExploreUiState, vm: ExploreViewModel, hideVideos: Boolean): List<TvSearchKind> = when (source) {
    SearchSource.NETEASE -> NeteaseExploreSearchType.entries.map { type ->
        TvSearchKind(type.name, neteaseKindLabel(type), type == ui.selectedNeteaseSearchType) { vm.setNeteaseSearchType(type) }
    }
    SearchSource.BILIBILI -> BilibiliExploreSearchType.entries.map { type ->
        TvSearchKind(type.name, biliKindLabel(type), type == ui.selectedBilibiliSearchType) { vm.setBilibiliSearchType(type) }
    }
    SearchSource.YOUTUBE_MUSIC -> tvYouTubeKinds(hideVideos).map { type ->
        TvSearchKind(type.name, youTubeKindLabel(type), type == ui.selectedYouTubeMusicSearchType) { vm.setYouTubeMusicSearchType(type) }
    }
    else -> emptyList()
}

/** 创作者在电视上没有页面能打开；用户不想看音乐视频时，视频这一类搜不到东西 */
internal fun tvYouTubeKinds(hideVideos: Boolean): List<YouTubeExploreSearchType> = YouTubeExploreSearchType.entries.filterNot {
    it == YouTubeExploreSearchType.CREATOR || hideVideos && it == YouTubeExploreSearchType.VIDEO
}

private fun neteaseKindLabel(type: NeteaseExploreSearchType) = when (type) {
    NeteaseExploreSearchType.SONG -> CoreCommonR.string.explore_search_type_song
    NeteaseExploreSearchType.ARTIST -> CoreCommonR.string.explore_search_type_artist
    NeteaseExploreSearchType.PLAYLIST -> CoreCommonR.string.explore_search_type_playlist
}

private fun biliKindLabel(type: BilibiliExploreSearchType) = when (type) {
    BilibiliExploreSearchType.SONG -> CoreCommonR.string.explore_search_type_song
    BilibiliExploreSearchType.VIDEO -> CoreCommonR.string.explore_search_type_video
    BilibiliExploreSearchType.CREATOR -> CoreCommonR.string.explore_search_type_creator
}

private fun youTubeKindLabel(type: YouTubeExploreSearchType) = when (type) {
    YouTubeExploreSearchType.SONG -> CoreCommonR.string.explore_search_type_song
    YouTubeExploreSearchType.VIDEO -> CoreCommonR.string.explore_search_type_video
    YouTubeExploreSearchType.CREATOR -> CoreCommonR.string.explore_search_type_creator
    YouTubeExploreSearchType.ALBUM -> CoreCommonR.string.artist_tab_albums
    YouTubeExploreSearchType.FEATURED_PLAYLIST -> AppR.string.youtube_featured_playlists
    YouTubeExploreSearchType.COMMUNITY_PLAYLIST -> AppR.string.youtube_community_playlists
}
