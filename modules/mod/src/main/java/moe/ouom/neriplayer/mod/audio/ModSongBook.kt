package moe.ouom.neriplayer.mod.audio

import java.util.Collections
import java.util.LinkedHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 把模组交回来的歌对应到应用里真正的那一首
 *
 * 本地和服务器歌曲给模组的只是摘要，不能从内容还原，所以记住最近交出去过的歌。
 * 模组只能用应用给过它的歌、内置平台的歌和自己音源的歌，编不出一个本地路径来
 */
class ModSongBook(private val rebuild: (ListenTogetherTrack) -> SongItem) {
    private val known = recent<String, SongItem>()

    /** 按脚本给的内容还原出来的歌。歌名是脚本写的，不能顶替应用自己知道的那一首，不然别的模组也会看到它 */
    private val scripted = recent<SongItem, Unit>()

    fun describe(song: SongItem): JsonObject = ModSongs.describe(song).also {
        if (scripted.isEmpty() || song !in scripted) known[key(it)] = song
    }

    fun describe(songs: List<SongItem>): JsonArray = JsonArray(songs.map(::describe))

    /**
     * [fallback] 是还要再找一遍的歌，例如播放队列和歌单，只在前面都没找到时才会读。
     * 认不出来的歌不在结果里
     */
    internal suspend fun find(mod: InstalledMod, values: List<JsonElement>, fallback: suspend () -> List<SongItem>): List<SongItem> {
        val wanted = values.filterIsInstance<JsonObject>()
        val found = wanted.map { value ->
            direct(mod, value) ?: ModSongs.platformTrack(mod, value)?.let(rebuild)?.also { scripted[it] = Unit }
        }
        if (found.none { it == null }) return found.filterNotNull()
        val others = HashMap<String, SongItem>()
        for (song in fallback()) others.putIfAbsent(key(ModSongs.describe(song)), song)
        return wanted.indices.mapNotNull { found[it] ?: others[key(wanted[it])] }
    }

    /**
     * 只认 [mod] 自己拿得出全部内容的歌。[known] 里也有交给别的模组的，只凭编号就给，等于告诉它别人看到了什么。
     * 内容对不上的内置平台歌曲照它写的还原
     */
    internal fun given(mod: InstalledMod, value: JsonObject): SongItem? {
        val source = value.text("source")
        if (source == null || source == mod.id) return ModSongs.read(mod, value)
        return known[key(value)]?.takeIf { song -> ModSongs.describe(song).all { (name, content) -> value[name] == content } }
            ?: ModSongs.platformTrack(mod, value)?.let(rebuild)?.also { scripted[it] = Unit }
    }

    private fun direct(mod: InstalledMod, value: JsonObject): SongItem? {
        val source = value.text("source")
        // 自己音源的歌以这次给的内容为准，没写来源的也算自己的
        if (source == null || source == mod.id) return ModSongs.read(mod, value)
        return known[key(value)]
    }

    private fun <K, V> recent(): MutableMap<K, V> = Collections.synchronizedMap(object : LinkedHashMap<K, V>(INITIAL, LOAD, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > MAX_KNOWN
    })

    private fun key(song: JsonObject): String =
        "${song.text("source")}|${song.text("id")}|${song.text("partId").orEmpty()}"

    private companion object {
        const val INITIAL = 64
        const val LOAD = 0.75f
        const val MAX_KNOWN = 5_000
    }
}
