package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.ModSongFacts
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** [missing] 是在这个音源里没找到的歌 */
class ModAddition(val added: Int, val missing: List<SongItem>)

/** 用户在应用里改模组音源的歌单。怎么改由脚本决定，失败一律抛 IOException */
class ModPlaylistEdits(private val manager: ModManager, private val catalog: ModCatalog) {
    fun canCreate(mod: InstalledMod): Boolean = offers(mod, "create")
    fun canAdd(mod: InstalledMod): Boolean = offers(mod, "add")
    fun canRemove(mod: InstalledMod): Boolean = offers(mod, "remove")
    fun canRename(playlist: ModPlaylist): Boolean = canEdit(playlist, "rename")
    fun canDelete(playlist: ModPlaylist): Boolean = canEdit(playlist, "delete")

    private fun canEdit(playlist: ModPlaylist, method: String): Boolean =
        playlist.editable && manager.find(playlist.modId)?.let { offers(it, method) } == true

    private fun offers(mod: InstalledMod, method: String): Boolean =
        mod.running && mod.isGranted(ModPermission.Source) && method in mod.contributions.source?.methods.orEmpty()

    suspend fun create(modId: String, title: String): ModPlaylist {
        val answer = call(modId, "source.create") { put("title", title) }
        val id = (if (answer is JsonObject) answer["id"] else answer) as? JsonPrimitive
        return ModPlaylist(modId, id?.contentOrNull?.takeIf(String::isNotEmpty) ?: throw IOException("create must return the id"), title)
    }

    suspend fun rename(playlist: ModPlaylist, title: String, description: String) {
        call(playlist.modId, "source.rename") {
            put("id", playlist.id)
            put("title", title)
            put("description", description)
        }
    }

    suspend fun delete(playlist: ModPlaylist) {
        call(playlist.modId, "source.delete") { put("id", playlist.id) }
    }

    /** 别处来的歌先在这个音源里找同一首，拿不准的不加，免得歌单里混进别的歌 */
    suspend fun add(playlist: ModPlaylist, songs: List<SongItem>): ModAddition {
        val found = songs.map { song -> if (ModSongs.sourceOf(song) == playlist.modId) song else sameSong(playlist.modId, song) }
        val usable = found.filterNotNull().distinctBy(SongItem::audioId)
        if (usable.isNotEmpty()) call(playlist.modId, "source.add") {
            put("id", playlist.id)
            put("songs", manager.book.describe(usable))
        }
        return ModAddition(usable.size, songs.filterIndexed { index, _ -> found[index] == null })
    }

    suspend fun remove(playlist: ModPlaylist, songs: List<SongItem>) {
        call(playlist.modId, "source.remove") {
            put("id", playlist.id)
            put("songs", manager.book.describe(songs))
        }
    }

    private suspend fun sameSong(modId: String, song: SongItem): SongItem? {
        val wanted = facts(song)
        val results = catalog.search(modId, "${wanted.title} ${wanted.artist}".trim(), page = 1).songs
        return manager.platforms.closest(wanted, results.map(::facts))?.takeIf { it.sure }?.let { results[it.index] }
    }

    private fun facts(song: SongItem) =
        ModSongFacts(song.customName ?: song.name, song.customArtist ?: song.artist, song.album, song.durationMs)

    private suspend fun call(modId: String, method: String, input: JsonObjectBuilder.() -> Unit): JsonElement =
        manager.call(modId, method, buildJsonObject(input), ModPermission.Source, WRITE_MILLIS, ModCaller(tapped = false))

    private companion object {
        const val WRITE_MILLIS = 60_000L
    }
}
