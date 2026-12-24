package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 播放器和歌单。歌曲一律经过 [book]，模组拿不到也编不出本地路径 */
internal class SongOperations(
    private val services: ModHostServices, private val book: ModSongBook, private val attention: ModAttention
) {
    private val player = services.player
    private val library = services.library

    val all: Map<String, Operation> = reading() + controls() + queueing() + roaming() + libraryReading() + libraryWriting()

    private fun reading() = mapOf(
        "player.current" to read { player.state().describe(book) },
        "player.queue" to read {
            val queue = player.queue()
            buildJsonObject {
                put("items", book.describe(queue.songs))
                put("index", queue.index)
            }
        },
        "player.lyrics" to read { player.lyrics()?.describe() ?: JsonNull }
    )

    private fun controls() = mapOf(
        "player.play" to control { player.play() },
        "player.pause" to control { player.pause() },
        "player.toggle" to control { player.toggle() },
        "player.next" to control { player.next() },
        "player.previous" to control { player.previous() },
        "player.seek" to control { input ->
            val position = input.primitive("positionMs")?.longOrNull ?: throw IOException("invalid position")
            player.seekTo(position.coerceAtLeast(0L))
        },
        "player.repeat" to control { input ->
            val mode = input.text("mode")
            player.setRepeat(ModRepeat.find(mode) ?: throw IOException("unknown repeat mode: $mode"))
        },
        "player.shuffle" to control { input -> player.setShuffle(input.flag("enabled")) },
        "player.speed" to control { input -> player.setSpeed(speed(input)) }
    )

    private fun speed(input: JsonElement): Float {
        val speed = input.decimal("speed")
        if (speed !in MIN_SPEED..MAX_SPEED) throw IOException("speed must be between $MIN_SPEED and $MAX_SPEED")
        return speed
    }

    private fun queueing() = mapOf(
        "player.playSongs" to Operation(ModPermission.PlayerControl) { mod, input ->
            val songs = songs(mod, input)
            // 认不出来的歌会被跳过，前面少了几首，序号就要跟着往前挪
            val wanted = input.list("songs").take((input.primitive("index")?.intOrNull ?: 0).coerceAtLeast(0))
            val index = if (wanted.isEmpty()) 0 else find(mod, wanted).size
            done { player.playSongs(songs, index.coerceIn(songs.indices)) }
        },
        "player.enqueue" to Operation(ModPermission.PlayerControl) { mod, input ->
            JsonPrimitive(player.enqueue(songs(mod, input), input.flag("next")))
        },
        "player.skipTo" to control { input ->
            val index = input.whole("index")
            if (index !in player.queue().songs.indices) throw IOException("the queue has no song $index")
            player.skipTo(index.toInt())
        }
    )

    private fun roaming() = mapOf(
        "player.startRadio" to Operation(ModPermission.PlayerControl) { mod, input -> done { services.radio.start(mod.id, seed(mod, input)) } },
        "player.stopRadio" to Operation(ModPermission.PlayerControl) { mod, _ -> done { services.radio.stop(mod.id) } },
        "player.radio" to Operation(ModPermission.PlayerControl) { mod, _ -> JsonPrimitive(services.radio.phase(mod.id).id) }
    )

    private fun libraryReading() = mapOf(
        "library.playlists" to Operation(ModPermission.LibraryRead) { _, _ ->
            JsonArray(library.playlists().map { it.describe() })
        },
        "library.songs" to Operation(ModPermission.LibraryRead) { _, input ->
            book.describe(library.songs(playlist(input)) ?: throw IOException("there is no such playlist"))
        },
        "library.isFavorite" to Operation(ModPermission.LibraryRead) { mod, input ->
            JsonPrimitive(library.isFavorite(song(mod, input)))
        }
    )

    private fun libraryWriting() = mapOf(
        "library.setFavorite" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val song = song(mod, input)
            val favorite = input.flag("favorite")
            if (favorite) requireSynced(mod, null) else confirmSynced(mod, null, listOf(song))
            done { library.setFavorite(song, favorite) }
        },
        "library.create" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val title = input.text("title").trim().take(MAX_TITLE_CHARS).ifEmpty { throw IOException("a playlist needs a title") }
            val songs = if (input.list("songs").isEmpty()) emptyList() else songs(mod, input)
            JsonPrimitive(library.create(title, songs).toString())
        },
        "library.add" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val id = playlist(input)
            requireSynced(mod, id)
            JsonPrimitive(library.add(id, songs(mod, input)))
        },
        "library.remove" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val id = playlist(input)
            val songs = songs(mod, input)
            confirmSynced(mod, id, songs)
            done { library.remove(id, songs) }
        }
    )

    /** 只能改本地歌单的模组，不能借着双向同步悄悄改平台账号 */
    private suspend fun confirmSynced(mod: InstalledMod, playlistId: Long?, songs: List<SongItem>) {
        library.syncedRemoval(playlistId, songs)?.let { attention.confirm(mod, services.screen, it) }
    }

    private suspend fun requireSynced(mod: InstalledMod, playlistId: Long?) {
        if (library.isSynced(playlistId)) attention.requirePerson(mod.id)
    }

    private fun read(answer: suspend () -> JsonElement) = Operation(ModPermission.PlayerRead) { _, _ -> answer() }

    private fun control(action: suspend (JsonElement) -> Unit) =
        Operation(ModPermission.PlayerControl) { _, input -> done { action(input) } }

    /** 交给模组的是文本，脚本里的数字放不下完整的编号 */
    private fun playlist(input: JsonElement): Long =
        input.text("id").toLongOrNull() ?: throw IOException("there is no such playlist")

    private suspend fun song(mod: InstalledMod, input: JsonElement): SongItem = song(mod, input, services::everySong)

    private suspend fun song(mod: InstalledMod, input: JsonElement, fallback: suspend () -> List<SongItem>): SongItem =
        book.find(mod, listOfNotNull((input as? JsonObject)?.get("song")), fallback).firstOrNull() ?: throw IOException(UNKNOWN_SONG)

    /** 从哪首开始放相近的，没写时为空 */
    private suspend fun seed(mod: InstalledMod, input: JsonElement): SongItem? =
        if (input.primitive("song") == JsonNull) null else song(mod, input, seedsFor(mod))

    /**
     * 种子会原样交给模组自己的音源，所以没有读取媒体库的权限时只认已经给过模组的歌，
     * 不然拿编号来试，就能知道用户的歌单里有什么
     */
    private fun seedsFor(mod: InstalledMod): suspend () -> List<SongItem> =
        if (mod.isGranted(ModPermission.LibraryRead)) services::everySong else ({ emptyList() })

    private suspend fun songs(mod: InstalledMod, input: JsonElement): List<SongItem> {
        val values = input.list("songs")
        if (values.size > MAX_SONGS) throw IOException("up to $MAX_SONGS songs at once")
        return find(mod, values).ifEmpty { throw IOException(UNKNOWN_SONG) }
    }

    private suspend fun find(mod: InstalledMod, values: List<JsonElement>): List<SongItem> =
        book.find(mod, values, services::everySong)

    private fun ModLibraryPlaylist.describe() = buildJsonObject {
        put("id", id.toString())
        put("title", title)
        put("songCount", songCount)
        put("favorites", favorites)
    }

    private fun ModLyrics.describe() = buildJsonObject {
        put("lyric", lyric)
        put("translated", translated)
        put("romanized", romanized)
    }

    internal companion object {
        private const val MAX_SONGS = 5_000
        private const val MAX_TITLE_CHARS = 100
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 4f
        const val UNKNOWN_SONG = "unknown song: pass a song the app gave you, or one of your own source"
    }
}

/** 事件和 `neri.player.current()` 用同一种格式 */
internal fun ModPlayerState.describe(book: ModSongBook): JsonObject = buildJsonObject {
    put("song", song?.let(book::describe) ?: JsonNull)
    put("playing", playing)
    put("positionMs", positionMs)
    put("durationMs", durationMs)
    put("repeat", repeat.id)
    put("shuffle", shuffle)
    // 单精度直接写出来会带一长串小数
    put("speed", speed.toString().toDouble())
    describe(limit)
}

/** 只有试听或者放不了的时候才有内容，平时三项都是 null。试听的 preview 总是一个对象，不知道是哪一段时里面是 null */
internal fun JsonObjectBuilder.describe(limit: PlaybackLimit?) {
    put("preview", if (limit?.kind == PlaybackLimit.Kind.Preview) describe(limit.preview ?: ModPreview()) else JsonNull)
    put("reason", limit?.reason)
    put("message", limit?.message)
}

private fun describe(preview: ModPreview): JsonObject = buildJsonObject {
    put("startMs", preview.startMs)
    put("endMs", preview.endMs)
}
