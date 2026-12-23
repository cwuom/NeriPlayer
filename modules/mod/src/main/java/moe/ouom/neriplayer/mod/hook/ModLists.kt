package moe.ouom.neriplayer.mod.hook

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 歌单之类的一张卡片，[id] 在同一组里不重复 */
class ModCard(val id: String, val title: String, val subtitle: String = "")

/**
 * 让模组整理应用里的列表：搜索结果、歌单和首页推荐
 *
 * 只认原来就有的内容，可以挑选、排序、改显示的名字，不能塞进别的东西，要加歌请注册音源。
 * 没有模组参与、模组没改或者没按时回答时，返回的就是传进来的那个列表
 */
class ModLists(private val manager: ModManager) {
    val changesPlaylists: Boolean get() = manager.hooks.isActive(ModHook.LoadPlaylist)
    val changesRecommendations: Boolean get() = manager.hooks.isActive(ModHook.Recommendations)

    suspend fun search(source: String, query: String, songs: List<SongItem>): List<SongItem> =
        songs(ModHook.SearchResults, mapOf("source" to source, "query" to query), songs)

    /** 真正拿去搜索的文字，界面上仍然是用户输入的那一句 */
    suspend fun query(source: String, text: String): String =
        manager.hooks.fold(ModHook.SearchQuery, text, QUERY_MILLIS, {
            buildJsonObject {
                put("source", source)
                put("query", it)
            }
        }) { _, current, answer ->
            val changed = if (answer is JsonObject) answer.text("query") else (answer as? JsonPrimitive)?.contentOrNull
            changed?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_QUERY_CHARS) ?: current
        }

    /**
     * [source] 是歌单来自哪里，本地歌单是 `local`，模组的歌单是模组的标识
     *
     * 本地歌单只能挑选和排序。改过名字的歌再被编辑或收藏，就会写进用户自己的歌单里
     */
    suspend fun playlist(source: String, id: String, title: String, songs: List<SongItem>): List<SongItem> {
        val place = place(source, id, title)
        return if (source == ModSongs.SOURCE_LOCAL) arrange(ModHook.LoadPlaylist, place, songs, manager.book::describe) { _, song, _, _ -> song }
        else songs(ModHook.LoadPlaylist, place, songs)
    }

    /** 列表里放的不是歌曲对象的歌单，例如视频收藏夹。只能挑选和排序 */
    suspend fun <T : Any> playlistOf(source: String, id: String, title: String, items: List<T>, asSong: (T) -> SongItem): List<T> =
        arrange(ModHook.LoadPlaylist, place(source, id, title), items, { manager.book.describe(asSong(it)) }) { _, item, _, _ -> item }

    /** 服务器的标识里带着是哪台服务器，和歌曲一样只给摘要 */
    private fun place(source: String, id: String, title: String) = mapOf(
        "source" to source, "id" to if (source == ModSongs.SOURCE_SERVER) ModManifestParser.sha256Hex(id).take(ID_CHARS) else id, "title" to title
    )

    /** 首页的一组歌曲 */
    suspend fun recommendedSongs(source: String, section: String, songs: List<SongItem>): List<SongItem> =
        songs(ModHook.Recommendations, mapOf("source" to source, "section" to section, "type" to "songs"), songs)

    /** 首页的一组歌单、专辑或视频 */
    suspend fun <T : Any> recommendedCards(
        source: String, section: String, cards: List<T>, describe: (T) -> ModCard
    ): List<T> = arrange(
        ModHook.Recommendations, mapOf("source" to source, "section" to section, "type" to "playlists"), cards,
        { card ->
            val shown = describe(card)
            buildJsonObject {
                put("id", shown.id)
                put("title", shown.title)
                put("subtitle", shown.subtitle)
            }
        }
    ) { _, card, _, _ -> card }

    /** 整理列表的权限只管挑选、排序和显示的名字，换封面是另一项权限，要用 `cover.load` */
    private suspend fun songs(hook: ModHook, place: Map<String, String>, songs: List<SongItem>): List<SongItem> =
        arrange(hook, place, songs, manager.book::describe) { mod, song, shown, answer -> song.edited(mod, shown, JsonObject(answer - "coverUrl")) }

    private suspend fun <T : Any> arrange(
        hook: ModHook, place: Map<String, String>, items: List<T>, describe: (T) -> JsonObject,
        change: (mod: InstalledMod, item: T, shown: JsonObject, answer: JsonObject) -> T
    ): List<T> {
        if (items.isEmpty() || !manager.hooks.isActive(hook)) return items
        val timeout = if (hook == ModHook.LoadPlaylist) PLAYLIST_MILLIS else LIST_MILLIS
        return manager.hooks.fold(hook, items, timeout, { current -> question(place, current.map(describe)) }) { modId, current, answer ->
            val mod = manager.find(modId) ?: throw ModStoppedException("mod is not installed")
            val chosen = answeredItems(answer) ?: return@fold current
            rebuild(current, describe, chosen) { item, shown, wanted -> change(mod, item, shown, wanted) }
        }
    }

    private fun question(place: Map<String, String>, items: List<JsonObject>): JsonElement =
        JsonObject(place.mapValues { JsonPrimitive(it.value) } + ("items" to JsonArray(items)))

    private fun <T : Any> rebuild(
        items: List<T>, describe: (T) -> JsonObject, answer: JsonArray, change: (T, JsonObject, JsonObject) -> T
    ): List<T> {
        val remaining = HashMap<String, MutableList<Pair<T, JsonObject>>>(items.size * 2)
        for (item in items) describe(item).let { shown -> remaining.getOrPut(songKey(shown)) { ArrayList(1) }.add(item to shown) }
        val arranged = answer.mapNotNull { wanted ->
            val fields = wanted as? JsonObject ?: return@mapNotNull null
            remaining[songKey(fields)]?.pick(fields.text("source"))?.let { (item, shown) -> change(item, shown, fields) }
        }
        val same = arranged.size == items.size && arranged.indices.all { arranged[it] === items[it] }
        return if (same) items else arranged
    }

    /** 本地歌单里，两个来源可能各有一首编号相同的歌。回答里没写来源又分不清是哪一首时，哪一首也不算 */
    private fun <T> MutableList<Pair<T, JsonObject>>.pick(source: String?): Pair<T, JsonObject>? {
        val sources = map { it.second.text("source") }
        val index = if (source == null) (if (sources.distinct().size == 1) 0 else -1) else sources.indexOfFirst { it == null || it == source }
        return if (index >= 0) removeAt(index) else null
    }

    private companion object {
        const val QUERY_MILLIS = 3_000L
        const val LIST_MILLIS = 5_000L

        /** 几千首的歌单光是交过去就要一会儿 */
        const val PLAYLIST_MILLIS = 10_000L
        const val MAX_QUERY_CHARS = 200
        const val ID_CHARS = 32
    }
}
