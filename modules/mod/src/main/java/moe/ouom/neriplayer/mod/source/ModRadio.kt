package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 一直放下去的电台，每次向平台要一批歌。没有写 radio 的用相似的歌接着放 */
class ModRadio(private val manager: ModManager) {
    private val calls = SourceCalls(manager)

    /** 从一首歌开始放。不给 [song] 时要平台自己会选歌才行 */
    fun canStart(modId: String, song: SongItem?): Boolean {
        val mod = manager.find(modId)?.takeIf(InstalledMod::signedIn) ?: return false
        return mod.offers("radio") || song != null && mod.offers("similar")
    }

    /** [recent] 是这一轮刚放过的，从旧到新 */
    suspend fun next(modId: String, song: SongItem?, recent: List<SongItem>): List<SongItem> {
        val radio = calls.find(modId, "radio")
        if (radio != null) return songs(radio, "radio") {
            put("song", song?.let(ModSongs::describe) ?: JsonNull)
            put("recent", buildJsonArray { recent.takeLast(MAX_RECENT).forEach { add(ModSongs.describe(it)) } })
        }
        val seed = recent.lastOrNull() ?: song ?: throw IOException("there is no song to start from")
        return similar(modId, seed)
    }

    suspend fun similar(modId: String, song: SongItem): List<SongItem> =
        songs(calls.find(modId, "similar") ?: throw IOException("the source has no similar songs"), "similar") {
            put("song", ModSongs.describe(song))
        }

    private suspend fun songs(mod: InstalledMod, method: String, input: JsonObjectBuilder.() -> Unit): List<SongItem> =
        listIn(calls.ask(mod, method, input = input), MAX_SONGS).mapNotNull { ModSongs.read(mod, it) }.distinctBy(SongItem::audioId)

    private companion object {
        const val MAX_RECENT = 20
        const val MAX_SONGS = 100
    }
}
