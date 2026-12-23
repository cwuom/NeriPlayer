package moe.ouom.neriplayer.mod.hook

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.runtime.ModStoppedException

/** 模组没让播放或下载一首歌。[title] 是用户看到的歌名 */
class ModRefusal(val modName: String, val hook: ModHook, val title: String)

/**
 * 放不放、下一首放什么、队列怎么排，以及正在播放的歌显示成什么样
 *
 * 拦下一首歌时会告诉 [onRefused]，用户才知道不是应用出了问题
 */
class ModPlayback(private val manager: ModManager, private val onRefused: (ModRefusal) -> Unit = {}) : ModGate {
    override val asksBeforePlay: Boolean get() = manager.hooks.isActive(ModHook.BeforePlay)
    override val asksBeforeDownload: Boolean get() = manager.hooks.isActive(ModHook.BeforeDownload)

    override suspend fun mayPlay(song: SongItem): Boolean = isAllowed(ModHook.BeforePlay, song, PLAY_MILLIS)

    override suspend fun mayDownload(song: SongItem): Boolean = isAllowed(ModHook.BeforeDownload, song, DOWNLOAD_MILLIS)

    override fun downloaded(song: SongItem) = manager.hooks.emit(ModHook.DownloadFinished) { about(song) }

    private suspend fun isAllowed(hook: ModHook, song: SongItem, timeoutMillis: Long): Boolean {
        val refusedBy = manager.hooks.firstAnswer(hook, about(song), timeoutMillis) { modId, answer ->
            modId.takeIf { refuses(answer) }
        } ?: return true
        val title = song.customName ?: song.name
        manager.logs.append(refusedBy, 'i', "${hook.id} refused: $title")
        onRefused(ModRefusal(manager.find(refusedBy)?.manifest?.name.orEmpty(), hook, title))
        return false
    }

    private fun refuses(answer: JsonElement): Boolean {
        val allowed = if (answer is JsonObject) answer["allow"] else answer
        return (allowed as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == false
    }

    /** 接下来该放的歌，null 表示照原来的顺序。[next] 是照原来的顺序会放的那一首 */
    suspend fun next(song: SongItem, next: SongItem?): SongItem? {
        val question = JsonObject(about(song) + ("next" to (next?.let(manager.book::describe) ?: JsonNull)))
        return manager.hooks.firstAnswer(ModHook.BeforeNext, question, NEXT_MILLIS) { modId, answer ->
            val chosen = (answer as? JsonObject)?.let { it["song"] ?: it } ?: throw IOException("expected a song")
            manager.songsOf(modId, listOf(chosen)).firstOrNull() ?: throw IOException("unknown song")
        }
    }

    /** 整个队列换成模组排好的样子。没有改动时返回传进来的那个列表 */
    suspend fun arrange(songs: List<SongItem>, index: Int): List<SongItem> {
        // 模组自己音源的歌交回来以后是重新认出来的，收藏时间之类的不一样，所以不比整首
        val playing = ModSongs.identity(songs[index])
        fun placeIn(queue: List<SongItem>) = queue.indexOfFirst { ModSongs.identity(it) == playing }
        return manager.hooks.fold(ModHook.ArrangeQueue, songs, QUEUE_MILLIS, { current ->
            buildJsonObject {
                put("songs", manager.book.describe(current))
                // 点的那首歌已经在放了，前一个模组动过顺序以后要重新找它
                put("index", placeIn(current))
            }
        }) { modId, current, answer ->
            val chosen = answeredItems(answer, "songs") ?: throw IOException("expected a list of songs")
            val arranged = manager.songsOf(modId, chosen.take(MAX_SONGS)).ifEmpty { current }
            // 模组可以不写正在放的歌。马上放回最前面，下一个模组才找得到它
            if (placeIn(arranged) >= 0) arranged else listOf(songs[index]) + arranged
        }
    }

    /** 修正歌名、歌手和封面。没有改动时返回同一个对象 */
    suspend fun details(song: SongItem): SongItem {
        val named = improve(ModHook.LoadMetadata, song) { it as? JsonObject }
        return improve(ModHook.LoadCover, named) { answer ->
            if (answer is JsonObject) answer
            else (answer as? JsonPrimitive)?.contentOrNull?.let { JsonObject(mapOf("coverUrl" to JsonPrimitive(it))) }
        }
    }

    private suspend fun improve(hook: ModHook, song: SongItem, read: (JsonElement) -> JsonObject?): SongItem =
        manager.hooks.fold(hook, song, DETAILS_MILLIS, ::about) { modId, current, answer ->
            val mod = manager.find(modId) ?: throw ModStoppedException("mod is not installed")
            val fields = read(answer) ?: return@fold current
            // 换封面的钩子只能换封面
            val allowed = if (hook == ModHook.LoadCover) JsonObject(fields.filterKeys { it == "coverUrl" }) else fields
            current.edited(mod, ModSongs.describe(current), allowed)
        }

    private fun about(song: SongItem): JsonObject = buildJsonObject { put("song", manager.book.describe(song)) }

    private companion object {
        const val PLAY_MILLIS = 3_000L
        const val DOWNLOAD_MILLIS = 5_000L
        const val NEXT_MILLIS = 15_000L
        const val QUEUE_MILLIS = 10_000L
        const val DETAILS_MILLIS = 15_000L
        const val MAX_SONGS = 5_000
    }
}
