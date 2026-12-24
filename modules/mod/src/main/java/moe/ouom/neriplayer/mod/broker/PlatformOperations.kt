package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 内置平台的账号
 *
 * 写入一次只做一件，免得几个模组同时改同一个歌单。删掉和取消喜欢没法撤销，
 * 所以只在用户刚点过这个模组时才允许，而且每次都要用户在手机上确认。
 * 给用户看的歌名和歌单名都重新从账号里读，脚本说了不算。改过什么、什么没改完，都写进模组的日志
 */
internal class PlatformOperations(
    private val services: ModHostServices,
    private val book: ModSongBook,
    private val attention: ModAttention,
    private val now: () -> Long,
    private val record: (modId: String, message: String) -> Unit
) {
    /** 每个模组各算各的，一个停不下来的脚本不会连累别的模组，也不会让平台把用户的账号当成机器人 */
    private class Use(now: () -> Long) {
        val gate = Semaphore(PARALLEL_LOOKUPS)
        val lookups = ModAllowance(LOOKUPS_PER_HOUR, now)
        val changes = ModAllowance(CHANGES_PER_HOUR, now)
    }

    /** 准备好的一次写入。[attempt] 和 [done] 写进日志，[removal] 不为空时先问用户 */
    private class Change(
        val attempt: String, val cost: Int, val removal: ModRemoval? = null, val done: (JsonElement) -> String,
        val run: suspend () -> JsonElement
    )

    private val platforms = services.platforms
    private val writing = Mutex()
    private val uses = ConcurrentHashMap<String, Use>()

    val all: Map<String, Operation> = reading() + matching() + writing() + removing()

    private fun reading() = mapOf(
        "platform.list" to Operation(ModPermission.PlatformRead) { _, _ ->
            JsonArray(platforms.all().map { platform ->
                buildJsonObject {
                    put("id", platform.id)
                    put("name", platform.name)
                    put("signedIn", platform.signedIn)
                }
            })
        },
        "platform.playlists" to read(LIST_COST) { input -> JsonArray(platforms.playlists(input.text("platform")).map { it.describe() }) },
        "platform.songs" to read(LIST_COST) { input -> book.describe(platforms.songs(input.text("platform"), input.text("id"))) },
        "platform.search" to read(1) { input ->
            book.describe(platforms.search(input.text("platform"), input.text("query").take(MAX_QUERY_CHARS)))
        }
    )

    private fun matching() = mapOf(
        "platform.match" to Operation(ModPermission.PlatformRead) { mod, input ->
            val platform = input.text("platform")
            val wanted = songs(mod, input, MAX_MATCHES)
            val use = use(mod)
            use.lookups.take(wanted.size, "lookups")
            val found = coroutineScope { wanted.map { song -> async { use.gate.withPermit { attempt(platform, song) } } }.awaitAll() }
            // 一首都没成多半是没登录或者断网，单独一首也是。有成的就把没成的写在它自己的位置上，别的歌不用重来
            if (found.all { it.isFailure }) throw checkNotNull(found.first().exceptionOrNull())
            JsonArray(found.map { it.fold({ match -> match?.describe() ?: JsonNull }, ::describe) })
        },
        "songs.closest" to Operation(null) { mod, input ->
            val candidates = input.list("candidates")
            if (candidates.size > MAX_CANDIDATES) record(mod.id, "songs.closest compared the first $MAX_CANDIDATES of ${candidates.size} candidates")
            platforms.closest(facts((input as JsonObject)["song"]), candidates.take(MAX_CANDIDATES).map(::facts))?.let {
                buildJsonObject {
                    put("index", it.index)
                    put("score", it.score)
                    put("sure", it.sure)
                }
            } ?: JsonNull
        }
    )

    private suspend fun attempt(platform: String, song: SongItem): Result<ModSongMatch?> = try {
        Result.success(platforms.match(platform, song))
    } catch (error: IOException) {
        Result.failure(error)
    }

    private fun writing() = mapOf(
        "platform.create" to write { _, input ->
            val title = input.text("title").trim().take(MAX_TITLE_CHARS).ifEmpty { throw IOException("a playlist needs a title") }
            Change("create the playlist $title", CREATE_COST, done = { "created the playlist $title" }) {
                JsonPrimitive(platforms.create(input.text("platform"), title))
            }
        },
        "platform.add" to write { mod, input ->
            val platform = input.text("platform")
            val id = input.text("id")
            val songs = ofPlatform(platform, songs(mod, input, MAX_SONGS))
            Change("add ${songs.size} songs to the playlist $id", songs.size, done = { "added $it of ${songs.size} songs to the playlist $id" }) {
                JsonPrimitive(platforms.add(platform, id, songs))
            }
        }
    )

    private fun removing() = mapOf(
        "platform.remove" to write { mod, input ->
            attention.require(mod.id, silent = false)
            val platform = input.text("platform")
            val id = input.text("id")
            val wanted = ofPlatform(platform, songs(mod, input, MAX_SONGS))
            val list = own(mod, platform) { it.id == id } ?: throw IOException("$id is not one of the user's own playlists")
            val songs = present(mod, platform, list, wanted)
            Change(
                "remove ${songs.size} songs from the playlist ${list.title}", songs.size, ModRemoval(nameOf(platform), list.title, songs),
                { "removed $it of ${songs.size} songs from the playlist ${list.title}" }
            ) { JsonPrimitive(platforms.remove(platform, id, songs)) }
        },
        "platform.setLiked" to write { mod, input ->
            val platform = input.text("platform")
            val liked = input.flag("liked")
            if (!liked) attention.require(mod.id, silent = false)
            val asked = ofPlatform(platform, listOf(song(mod, input)))
            if (liked) like(platform, asked.single()) else {
                val list = own(mod, platform) { it.liked } ?: throw IOException("$platform has no list of liked songs")
                unlike(platform, list, present(mod, platform, list, asked).single())
            }
        }
    )

    private fun like(platform: String, song: SongItem) = Change("like ${song.name}", 1, done = { "liked ${song.name}" }) {
        done { platforms.setLiked(platform, song, true) }
    }

    /** 从“喜欢”的那个歌单里移出。歌单的编号只属于一个账号，用户看着确认窗口时换了账号，就不会改到另一个账号里 */
    private suspend fun unlike(platform: String, list: ModPlatformPlaylist, song: SongItem) =
        Change("unlike ${song.name}", 1, ModRemoval(nameOf(platform), null, listOf(song)), { "unliked ${song.name}" }) {
            done { platforms.remove(platform, list.id, listOf(song)) }
        }

    private suspend fun nameOf(platform: String): String = platforms.all().firstOrNull { it.id == platform }?.name ?: platform

    private suspend fun own(mod: InstalledMod, platform: String, which: (ModPlatformPlaylist) -> Boolean): ModPlatformPlaylist? =
        look(mod, LIST_COST) { platforms.playlists(platform).singleOrNull(which) }

    /** 账号里的那几首。有一首不在歌单里就整个不做，不然用户看到的和脚本以为的对不上 */
    private suspend fun present(mod: InstalledMod, platform: String, list: ModPlatformPlaylist, wanted: List<SongItem>): List<SongItem> {
        val found = look(mod, LIST_COST) { platforms.find(platform, list.id, wanted) }.distinctBy(ModSongs::identity)
        val missing = wanted.distinctBy(ModSongs::identity).size - found.size
        if (missing > 0) throw IOException("$missing of these songs are not in the playlist ${list.title}")
        return found
    }

    private fun use(mod: InstalledMod): Use = uses.computeIfAbsent(mod.id) { Use(now) }

    private suspend fun <T> look(mod: InstalledMod, cost: Int, action: suspend () -> T): T {
        val use = use(mod)
        use.lookups.take(cost, "lookups")
        return use.gate.withPermit { action() }
    }

    private fun read(cost: Int, answer: suspend (JsonElement) -> JsonElement) =
        Operation(ModPermission.PlatformRead) { mod, input -> look(mod, cost) { answer(input) } }

    /** 等用户回答的时候不占着写入的位置 */
    private fun write(prepare: suspend (InstalledMod, JsonElement) -> Change) = Operation(ModPermission.PlatformWrite) { mod, input ->
        attention.requirePerson(mod.id)
        val platform = input.text("platform")
        val change = prepare(mod, input)
        use(mod).changes.take(change.cost, "changes")
        change.removal?.let { attention.confirm(mod, services.screen, it) }
        val answer = writing.withLock {
            try {
                change.run()
            } catch (stopped: Exception) {
                // 被停用打断时也算，那时可能已经改了一部分
                record(mod.id, "$platform: could not finish, some of it may be done: ${change.attempt}: ${stopped.message}")
                throw stopped
            }
        }
        record(mod.id, "$platform: ${change.done(answer)}")
        answer
    }

    private suspend fun songs(mod: InstalledMod, input: JsonElement, limit: Int): List<SongItem> {
        val values = input.list("songs")
        if (values.size > limit) throw IOException("up to $limit songs at once")
        return find(mod, values)
    }

    private suspend fun song(mod: InstalledMod, input: JsonElement): SongItem =
        find(mod, listOfNotNull((input as? JsonObject)?.get("song"))).first()

    /** 少了一首结果就对不上位置，所以有一首认不出来就算失败 */
    private suspend fun find(mod: InstalledMod, values: List<JsonElement>): List<SongItem> =
        book.find(mod, values, services::everySong).also {
            if (it.isEmpty() || it.size != values.size) throw IOException(SongOperations.UNKNOWN_SONG)
        }

    private fun ofPlatform(platform: String, songs: List<SongItem>): List<SongItem> = songs.onEach {
        if (ModSongs.sourceOf(it) != platform) {
            throw IOException("${it.name} is not a song from $platform, look it up with neri.platform.match first")
        }
    }

    private fun facts(value: JsonElement?): ModSongFacts {
        val song = value as? JsonObject ?: throw IOException("expected a song with a title")
        fun text(name: String) = (song[name] as? JsonPrimitive)?.contentOrNull.orEmpty().take(MAX_QUERY_CHARS)
        return ModSongFacts(text("title"), text("artist"), text("album"), song.primitive("durationMs")?.longOrNull ?: 0L)
    }

    private fun ModPlatformPlaylist.describe() = buildJsonObject {
        put("id", id)
        put("title", title)
        put("songCount", songCount)
        put("liked", liked)
        put("coverUrl", coverUrl)
    }

    private fun ModSongMatch.describe() = buildJsonObject {
        put("song", book.describe(song))
        put("score", score)
        put("sure", sure)
    }

    private fun describe(error: Throwable) = buildJsonObject {
        put("song", JsonNull)
        put("score", 0)
        put("sure", false)
        put("error", error.message ?: "failed")
    }

    private companion object {
        const val MAX_QUERY_CHARS = 200
        const val MAX_TITLE_CHARS = 40
        const val MAX_MATCHES = 200
        const val MAX_CANDIDATES = 200
        const val MAX_SONGS = 1_000
        const val PARALLEL_LOOKUPS = 3

        /** 同步几千首歌也够用，只是要慢一点 */
        const val LOOKUPS_PER_HOUR = 6_000
        const val CHANGES_PER_HOUR = 4_000

        /** 读一个歌单往往要分很多页 */
        const val LIST_COST = 10
        const val CREATE_COST = 50
    }
}
