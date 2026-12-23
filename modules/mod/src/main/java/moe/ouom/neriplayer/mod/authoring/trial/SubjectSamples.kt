package moe.ouom.neriplayer.mod.authoring.trial

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars

/** 试运行菜单项和按钮时，说的是哪一首歌、哪个歌单。写了就用写的，没写时用正在播放的歌或者编一个 */
internal class SubjectSamples(private val manager: ModManager, private val fallback: SongItem) {
    /** [given] 里写了哪一种就用哪一种，都没写时用菜单项声明的第一种 */
    suspend fun forMenu(modId: String, id: String, given: JsonObject, playing: SongItem?): ModSubject {
        val targets = manager.find(modId)?.contributions?.menu?.firstOrNull { it.id == id }?.targets.orEmpty()
        return of(modId, targets.firstOrNull(given::containsKey) ?: targets.firstOrNull() ?: ModSubject.SONG, given, playing)
    }

    /** 首页、媒体库和探索页上的按钮不说是哪一个 */
    suspend fun forBar(modId: String, id: String, given: JsonObject, playing: SongItem?): ModSubject? {
        val place = manager.find(modId)?.contributions?.buttons?.firstOrNull { it.id == id }?.place ?: return null
        val kind = if (place == ModBars.PLAYER) ModSubject.SONG else ModSubject.COLLECTIONS.firstOrNull { ModBars.topOf(it) == place } ?: return null
        return of(modId, kind, given, playing)
    }

    private suspend fun of(modId: String, kind: String, given: JsonObject, playing: SongItem?): ModSubject = when (kind) {
        ModSubject.SONG -> ModSubject.Song(song(modId, given) ?: playing ?: fallback)
        ModSubject.SONGS -> ModSubject.Songs((given["songs"] as? JsonArray)?.let { find(modId, it) } ?: listOf(playing ?: fallback))
        else -> collection(kind, given[kind] as? JsonObject ?: JsonObject(emptyMap()))
    }

    /** 写了平台和编号的，和模组自己把歌交给应用时一样认 */
    suspend fun song(modId: String, given: JsonObject): SongItem? = (given["song"] as? JsonObject)?.let { find(modId, listOf(it)).first() }

    private suspend fun find(modId: String, values: List<JsonElement>): List<SongItem> {
        val mod = manager.find(modId) ?: return emptyList()
        return manager.book.find(mod, values) { emptyList() }.ifEmpty {
            throw IOException("that song is not usable, it needs source (netease, bilibili or youtube), id and title")
        }
    }

    private fun collection(kind: String, given: JsonObject): ModSubject {
        fun text(name: String) = (given[name] as? JsonPrimitive)?.contentOrNull
        return ModSubject.Collection(
            kind, text("platform") ?: "netease", text("id") ?: "1", text("title") ?: "Sample", text("coverUrl"), text("creator"),
            (given["songCount"] as? JsonPrimitive)?.intOrNull
        )
    }
}
