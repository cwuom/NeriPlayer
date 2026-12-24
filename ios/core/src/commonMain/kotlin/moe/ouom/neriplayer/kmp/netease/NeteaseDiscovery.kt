package moe.ouom.neriplayer.kmp.netease

import kotlinx.serialization.json.put
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.HotSearch
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.string

/** 发现类内容：热搜、联想词、分类歌单、新专辑、热门歌手、相似歌曲 */
internal class NeteaseDiscovery(private val transport: NeteaseTransport) {
    suspend fun hotSearches(): List<HotSearch> =
        transport.weapi("/hotsearchlist/get").requireNeteaseOk("hot searches").list("data").mapNotNull { item ->
            item.string("searchWord")?.takeIf { it.isNotBlank() }?.let { word ->
                HotSearch(word = word, note = item.string("content").orEmpty().trim(), isRising = (item.int("iconType") ?: 0) > 0)
            }
        }

    suspend fun suggestions(keyword: String): List<String> =
        transport.weapi("/search/suggest/keyword") { put("s", keyword) }
            .requireNeteaseOk("suggestions")["result"].list("allMatch").mapNotNull { it.string("keyword") }.distinct()

    suspend fun playlists(category: String, page: Int): SearchPage {
        val root = transport.weapi("/playlist/list") {
            put("cat", category)
            put("order", "hot")
            put("limit", PAGE_SIZE)
            put("offset", page * PAGE_SIZE)
            put("total", true)
        }.requireNeteaseOk("category")
        return SearchPage(
            collections = root.list("playlists").mapNotNull { it.toNeteasePlaylist() },
            hasMore = root.bool("more")
        )
    }

    suspend fun newAlbums(): List<CollectionRef> =
        transport.weapi("/discovery/newAlbum") { put("area", "ALL") }
            .requireNeteaseOk("new albums").list("albums").mapNotNull { it.toNeteaseAlbum() }

    suspend fun hotArtists(): List<CollectionRef> =
        transport.weapi("/artist/top") {
            put("limit", 20)
            put("offset", 0)
            put("total", true)
        }.requireNeteaseOk("hot artists").list("artists").mapNotNull { it.toNeteaseArtist() }

    suspend fun similarSongs(songId: String): List<Song> =
        transport.weapi("/v1/discovery/simiSong") {
            put("songid", songId)
            put("limit", 30)
            put("offset", 0)
        }.requireNeteaseOk("similar songs").list("songs").mapNotNull { it.toNeteaseSong() }

    private companion object {
        const val PAGE_SIZE = 30
    }
}
