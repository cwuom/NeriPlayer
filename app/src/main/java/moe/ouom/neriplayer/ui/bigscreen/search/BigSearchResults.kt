package moe.ouom.neriplayer.ui.bigscreen.search

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.tab.BilibiliExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType

/** 一条搜索结果：能直接播放的歌，或者能点进去的歌单、专辑、歌手 */
internal sealed interface BigSearchResult {
    val key: String

    class Song(override val key: String, val song: SongItem, val index: Int) : BigSearchResult
    class Collection(override val key: String, val collection: BigCollection, val subtitle: String?) : BigSearchResult
}

@Immutable
internal class BigSearchState(
    val results: List<BigSearchResult> = emptyList(),
    val songs: List<SongItem> = emptyList(),
    val searching: Boolean = false,
    val error: UiText? = null,
    val more: BigMore = BigMore(available = false, loading = false, load = {}),
    val offline: Boolean = false
)

/** 平台搜到的内容；电视上还没有页面能打开的那几种不列出来 */
internal fun bigSearchResults(items: List<ExploreSearchResult>, songs: List<SongItem>): List<BigSearchResult> {
    val positions = HashMap<String, Int>(songs.size * 2)
    songs.forEachIndexed { index, song -> positions.putIfAbsent(song.stableKey(), index) }
    return items.mapNotNull { item ->
        when (item) {
            is ExploreSearchResult.Song -> positions[item.song.stableKey()]?.let { BigSearchResult.Song(item.stableKey, item.song, it) }
            is ExploreSearchResult.Playlist -> found(item, BigCollection.Netease(item.playlist))
            is ExploreSearchResult.YouTubePlaylist -> found(item, BigCollection.YouTube(item.playlist), item.playlist.subtitle)
            is ExploreSearchResult.BilibiliPlaylist -> found(item, BigCollection.Bili(item.playlist), item.playlist.subtitle)
            is ExploreSearchResult.BilibiliCreator -> found(item, BigCollection.BiliUploader(item.creator))
            is ExploreSearchResult.Artist -> found(item, BigCollection.NeteaseArtist(item.result.artist, item.result.picUrl))
            is ExploreSearchResult.ModCollection -> modCollection(item)
            is ExploreSearchResult.YouTubeCreator, is ExploreSearchResult.Notice,
            is ExploreSearchResult.PodcastRadio -> null
        }
    }.distinctBy { it.key }
}

private fun found(item: ExploreSearchResult, collection: BigCollection, subtitle: String? = null) =
    BigSearchResult.Collection(item.stableKey, collection, subtitle?.ifBlank { null })

private fun modCollection(item: ExploreSearchResult.ModCollection): BigSearchResult? = when (item.target.kind) {
    ModTargetKind.Playlist -> found(item, BigCollection.ModList(item.target.toPlaylist()))
    ModTargetKind.Album -> found(item, BigCollection.ModRecord(item.target.toAlbum()), item.target.subtitle)
    else -> null
}

internal fun bigModResults(items: ModItems): List<BigSearchResult> =
    items.songs.mapIndexed { index, song -> BigSearchResult.Song("song#$index", song, index) } +
        items.albums.map { BigSearchResult.Collection("album#${it.id}", BigCollection.ModRecord(it), it.artist.ifBlank { null }) } +
        items.playlists.map { BigSearchResult.Collection("list#${it.id}", BigCollection.ModList(it), it.creator.ifBlank { null }) }

/** 每个来源能搜的种类，名字和手机界面一样 */
@Immutable
internal class BigSearchKind(val key: String, @StringRes val labelRes: Int, val selected: Boolean, val select: () -> Unit)

internal fun bigSearchKinds(source: SearchSource, ui: ExploreUiState, vm: ExploreViewModel, hideVideos: Boolean): List<BigSearchKind> = when (source) {
    SearchSource.NETEASE -> NeteaseExploreSearchType.entries.map { type ->
        BigSearchKind(type.name, neteaseKindLabel(type), type == ui.selectedNeteaseSearchType) { vm.setNeteaseSearchType(type) }
    }
    SearchSource.BILIBILI -> BilibiliExploreSearchType.entries.map { type ->
        BigSearchKind(type.name, biliKindLabel(type), type == ui.selectedBilibiliSearchType) { vm.setBilibiliSearchType(type) }
    }
    SearchSource.YOUTUBE_MUSIC -> bigYouTubeKinds(hideVideos).map { type ->
        BigSearchKind(type.name, youTubeKindLabel(type), type == ui.selectedYouTubeMusicSearchType) { vm.setYouTubeMusicSearchType(type) }
    }
    else -> emptyList()
}

/** 创作者在电视上没有页面能打开；用户不想看音乐视频时，视频这一类搜不到东西 */
internal fun bigYouTubeKinds(hideVideos: Boolean): List<YouTubeExploreSearchType> = YouTubeExploreSearchType.entries.filterNot {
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
