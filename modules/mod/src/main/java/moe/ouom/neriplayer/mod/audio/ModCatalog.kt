package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModStoppedException

/** 界面浏览模组音源的入口，失败一律抛 IOException */
class ModCatalog(private val manager: ModManager, private val platforms: LxPlatforms) {
    /**
     * [sourceId] 是模组标识，或者洛雪某个平台的 [LxPlatform.sourceId]。平台是翻到没有新歌为止
     *
     * [kind] 是搜哪一类，不写就是搜歌
     */
    suspend fun search(sourceId: String, query: String, page: Int, kind: ModListKind? = null): ModPage {
        val platform = LxPlatform.ofSource(sourceId) ?: return searchMod(sourceId, query, page, kind)
        val songs = platforms.search(platform, query, page).distinctBy(SongItem::audioId)
        return ModPage(ModItems(songs), hasMore = songs.isNotEmpty())
    }

    private suspend fun searchMod(modId: String, query: String, page: Int, kind: ModListKind?): ModPage =
        reader(modId).page(kind?.listType ?: ModListType.Songs, call(modId, "source.search") {
            put("query", query)
            put("page", page)
            if (kind != null) put("kind", kind.id)
        })

    /** 搜索建议。[text] 为空时是热搜 */
    suspend fun suggest(modId: String, text: String): List<String> =
        ModListings.suggestions(call(modId, "source.suggest") { put("text", text) })

    suspend fun playlists(modId: String): List<ModPlaylist> {
        val reader = reader(modId)
        return ModListings.items(call(modId, "source.playlists") {}).mapNotNull(reader::playlist)
    }

    /** 歌单和专辑都可以只给一串歌，也可以给 { items, title, … }，标题和简介就一起换成新的 */
    suspend fun playlistSongs(playlist: ModPlaylist, page: Int): ModSongPage {
        val reader = reader(playlist.modId)
        val answer = songs(playlist.modId, "source.playlist", playlist.id, page)
        return reader.songPage(answer).copy(playlist = (answer as? JsonObject)?.let { reader.fill(playlist, it) } ?: playlist)
    }

    suspend fun albumSongs(album: ModAlbum, page: Int): ModSongPage {
        val reader = reader(album.modId)
        val answer = songs(album.modId, "source.album", album.id, page)
        return reader.songPage(answer).copy(album = (answer as? JsonObject)?.let { reader.fill(album, it) } ?: album)
    }

    private suspend fun songs(modId: String, method: String, id: String, page: Int): JsonElement = call(modId, method) {
        put("id", id)
        put("page", page)
    }

    suspend fun artist(artist: ModArtist): ModArtistPage =
        reader(artist.modId).artistPage(artist, call(artist.modId, "source.artist") { put("id", artist.id) })

    suspend fun artistItems(artist: ModArtist, tab: ModListKind, page: Int): ModPage =
        reader(artist.modId).page(tab.listType, call(artist.modId, "source.artistItems") {
            put("id", artist.id)
            put("tab", tab.id)
            put("page", page)
        })

    /** 探索页。没有分页的来源只有第一页，[tag] 是用户选的分类 */
    suspend fun explore(modId: String, tag: String? = null, page: Int = 1): ModExplorePage {
        val reader = reader(modId)
        val answer = call(modId, "source.explore") {
            if (tag != null) put("tag", tag)
            if (page > 1) put("page", page)
        }
        return ModExplorePage(reader.sections(answer), ModListings.hasMore(answer))
    }

    /** 一个分区完整的内容，从第一页开始 */
    suspend fun exploreMore(modId: String, section: String, type: ModListType, page: Int): ModPage =
        reader(modId).page(type, call(modId, "source.exploreMore") {
            put("section", section)
            put("page", page)
        })

    /** 首页的分区。原样交出去才好存起来，下次打开应用先显示存着的 */
    suspend fun home(modId: String): JsonElement = call(modId, "source.home") {}

    /** 认不出来的内容当作没有，存着的那一份可能是以前的版本留下的 */
    fun homeSections(modId: String, answer: JsonElement): List<ModExploreSection> =
        try { found(modId)?.sections(answer).orEmpty() } catch (_: IOException) { emptyList() }

    /** 脚本给出的一个歌单。模组已经卸载或者内容不完整时是空的 */
    fun playlistOf(modId: String, value: JsonElement): ModPlaylist? = found(modId)?.playlist(value)
    fun albumOf(modId: String, value: JsonElement): ModAlbum? = found(modId)?.album(value)
    fun artistOf(modId: String, value: JsonElement): ModArtist? = found(modId)?.artist(value)

    private fun found(modId: String): ModListings? = manager.find(modId)?.let(::ModListings)

    private fun reader(modId: String) = found(modId) ?: throw ModStoppedException("mod is not installed")

    /** 有人正看着这一页，脚本可以弹出窗口说明情况，但不是用户点出来的 */
    private suspend fun call(modId: String, method: String, payload: JsonObjectBuilder.() -> Unit): JsonElement =
        manager.call(modId, method, buildJsonObject(payload), ModPermission.Source, caller = ModCaller(tapped = false))
}
