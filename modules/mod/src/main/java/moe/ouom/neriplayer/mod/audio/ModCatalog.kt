package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.store.InstalledMod

data class ModSongPage(val songs: List<SongItem>, val hasMore: Boolean)

/** [editable] 为假的是别人的歌单，只能听不能改。[group] 是模组给的分组，例如自己建的和收藏的 */
data class ModPlaylist(
    val modId: String,
    val id: String,
    val title: String,
    val description: String = "",
    val coverUrl: String? = null,
    val songCount: Int? = null,
    val editable: Boolean = true,
    val group: String = ""
)

/** 探索页的一个分区，歌单和歌曲二选一 */
data class ModExploreSection(
    val title: String,
    val playlists: List<ModPlaylist> = emptyList(),
    val songs: List<SongItem> = emptyList()
)

/** 界面浏览模组音源的入口，失败一律抛 IOException */
class ModCatalog(private val manager: ModManager, private val platforms: LxPlatforms) {
    /** [sourceId] 是模组标识，或者洛雪某个平台的 [LxPlatform.sourceId]。平台是翻到没有新歌为止 */
    suspend fun search(sourceId: String, query: String, page: Int): ModSongPage {
        val platform = LxPlatform.ofSource(sourceId) ?: return searchMod(sourceId, query, page)
        val songs = platforms.search(platform, query, page).distinctBy(SongItem::audioId)
        return ModSongPage(songs, hasMore = songs.isNotEmpty())
    }

    private suspend fun searchMod(modId: String, query: String, page: Int): ModSongPage =
        songs(modId, call(modId, "source.search") {
            put("query", query)
            put("page", page)
        })

    suspend fun playlists(modId: String): List<ModPlaylist> {
        val mod = require(modId)
        return items(call(modId, "source.playlists") {}).mapNotNull { playlist(mod, it) }
    }

    suspend fun playlistSongs(playlist: ModPlaylist, page: Int): ModSongPage =
        songs(playlist.modId, call(playlist.modId, "source.playlist") {
            put("id", playlist.id)
            put("page", page)
        })

    suspend fun explore(modId: String): List<ModExploreSection> {
        val mod = require(modId)
        return items(call(modId, "source.explore") {}).filterIsInstance<JsonObject>().take(MAX_SECTIONS).map { section ->
            val content = items(section)
            if (section.text("type") == "songs") {
                ModExploreSection(section.title(), songs = content.mapNotNull { ModSongs.read(mod, it) })
            } else {
                ModExploreSection(section.title(), playlists = content.mapNotNull { playlist(mod, it) })
            }
        }.filter { it.playlists.isNotEmpty() || it.songs.isNotEmpty() }
    }

    /** 脚本给出的一个歌单。模组已经卸载或者内容不完整时是空的 */
    fun playlistOf(modId: String, value: JsonElement): ModPlaylist? = manager.find(modId)?.let { playlist(it, value) }

    private fun require(modId: String): InstalledMod = manager.find(modId) ?: throw ModStoppedException("mod is not installed")

    private suspend fun call(
        modId: String, method: String, arguments: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonElement = manager.call(modId, method, buildJsonObject(arguments), ModPermission.Source, caller = ModCaller(tapped = false))

    private fun songs(modId: String, answer: JsonElement): ModSongPage {
        val mod = require(modId)
        val hasMore = ((answer as? JsonObject)?.get("hasMore") as? JsonPrimitive)?.booleanOrNull == true
        val songs = items(answer).mapNotNull { ModSongs.read(mod, it) }.distinctBy(SongItem::audioId)
        return ModSongPage(songs, hasMore && songs.isNotEmpty())
    }

    private fun playlist(mod: InstalledMod, value: JsonElement): ModPlaylist? {
        val fields = value as? JsonObject ?: return null
        val id = fields.text("id")?.takeIf(String::isNotEmpty) ?: return null
        return ModPlaylist(
            modId = mod.id,
            id = id,
            title = fields.title().ifBlank { return null },
            description = fields.text("description").orEmpty().take(MAX_TEXT_CHARS),
            coverUrl = ModSongs.cover(mod, fields),
            songCount = (fields["songCount"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 },
            editable = (fields["editable"] as? JsonPrimitive)?.booleanOrNull != false,
            group = fields.text("group").orEmpty().trim().take(MAX_GROUP_CHARS)
        )
    }

    /** 可以直接返回数组，也可以返回 { items } */
    private fun items(answer: JsonElement): List<JsonElement> = when (answer) {
        is JsonArray -> answer
        is JsonObject -> (answer["items"] as? JsonArray).orEmpty()
        JsonNull -> emptyList()
        else -> throw IOException("expected a list")
    }.take(MAX_ITEMS)

    private fun JsonObject.title(): String = text("title").orEmpty().take(MAX_TEXT_CHARS)

    private companion object {
        const val MAX_ITEMS = 1000
        const val MAX_SECTIONS = 20
        const val MAX_TEXT_CHARS = 512
        const val MAX_GROUP_CHARS = 60
    }
}
