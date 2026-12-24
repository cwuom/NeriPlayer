package moe.ouom.neriplayer.mod.broker.data

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.done
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.broker.text
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 整个歌单的改动、应用里收藏的歌单专辑歌手，以及平台账号里看得到的那些
 *
 * 平台那边只读，改自己平台歌单的操作在 [moe.ouom.neriplayer.mod.broker.PlatformOperations]
 */
internal class CollectionOperations(
    private val data: ModUserData,
    private val attention: ModAttention,
    private val book: ModSongBook,
    private val songs: ModSongPicker,
    private val record: (modId: String, message: String) -> Unit,
    now: () -> Long
) {
    private val quota = ModQuota(PLATFORM_READS_PER_HOUR, "platform reads", now)
    private val playlists = data.playlists
    private val saved = data.saved
    private val shelves = data.shelves

    val all: Map<String, Operation> = editing() + savedReading() + saving() + shelfReading()

    private fun editing() = mapOf(
        "library.rename" to Operation(ModPermission.LibraryWrite) { _, input ->
            val title = input.text("title").trim().take(MAX_TITLE_CHARS).ifEmpty { throw IOException("a playlist needs a title") }
            JsonPrimitive(playlists.rename(playlist(input), title))
        },
        "library.reorder" to Operation(ModPermission.LibraryWrite) { mod, input ->
            done { playlists.reorder(playlist(input), songs.pick(mod, input, MAX_SONGS)) }
        },
        "library.delete" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val playlist = playlists.own(playlist(input))
            attention.agree(
                mod, data.consent, ModConsentRequest(ModConsentAction.DeletePlaylist, emptyList(), playlist.title, playlist.songCount)
            )
            playlists.delete(playlist.id)
            record(mod.id, "deleted the playlist ${playlist.title}")
            JsonNull
        }
    )

    private fun savedReading() = mapOf(
        "library.saved" to Operation(ModPermission.LibraryRead) { _, input ->
            val kind = input.primitive("kind")?.contentOrNull?.let(::kind)
            JsonArray(saved.all().filter { kind == null || it.kind == kind }.map { it.describe() })
        },
        "library.isSaved" to Operation(ModPermission.LibraryRead) { _, input ->
            val item = key(input)
            JsonPrimitive(saved.all().any(item::sameAs))
        },
        "library.savedSongs" to Operation(ModPermission.LibraryRead) { _, input -> book.describe(saved.songs(key(input))) }
    )

    /** 只改手机上的收藏，用户随时能自己改回来，所以不再问一遍 */
    private fun saving() = mapOf(
        "library.save" to Operation(ModPermission.LibraryWrite) { mod, input ->
            val item = item(mod, input)
            val contents = if (item.kind == ModCollectionKind.Artist) emptyList() else {
                // 收藏歌单要连歌一起记下来，等于读了一遍平台上的内容
                if (!mod.isGranted(ModPermission.PlatformRead)) throw ModDeniedException(
                    ModPermission.PlatformRead, "saving ${item.kind.id}s reads their songs and also needs ${ModPermission.PlatformRead.id}"
                )
                quota.take(mod.id)
                shelves.songs(item)
            }
            done { saved.save(item, contents) }
        },
        "library.unsave" to Operation(ModPermission.LibraryWrite) { _, input -> done { saved.remove(key(input)) } }
    )

    private fun shelfReading() = mapOf(
        "platform.offers" to Operation(ModPermission.PlatformRead) { _, input ->
            JsonArray(shelves.offers(input.text("platform")).map(::JsonPrimitive))
        },
        "platform.collections" to readShelf { input ->
            JsonArray(shelves.collections(input.text("platform"), input.text("what")).map { it.describe() })
        },
        "platform.tracks" to readShelf { input -> book.describe(shelves.tracks(input.text("platform"), input.text("what"))) },
        "platform.songsOf" to readShelf { input -> book.describe(shelves.songs(key(input))) },
        "platform.song" to readShelf { input -> shelves.song(input.text("platform"), id(input))?.let(book::describe) ?: JsonNull },
        "platform.lyrics" to readShelf { input -> shelves.lyrics(input.text("platform"), id(input))?.describe() ?: JsonNull }
    )

    private fun readShelf(answer: suspend (JsonElement) -> JsonElement) = Operation(ModPermission.PlatformRead) { mod, input ->
        quota.take(mod.id)
        answer(input)
    }

    private fun playlist(input: JsonElement): Long =
        input.text("id").toLongOrNull() ?: throw IOException("there is no such playlist")

    private fun key(input: JsonElement) = ModCollection(input.text("platform"), kind(input.text("kind")), id(input))

    private fun id(input: JsonElement): String =
        input.text("id").takeIf(COLLECTION_ID::matches) ?: throw IOException("that id did not come from the app")

    private fun kind(id: String): ModCollectionKind = ModCollectionKind.find(id)
        ?: throw IOException("unknown kind: $id, use one of ${ModCollectionKind.entries.joinToString { it.id }}")

    private fun item(mod: InstalledMod, input: JsonElement): ModCollection = key(input).copy(
        title = input.text("title").trim().take(MAX_TITLE_CHARS).ifEmpty { throw IOException("title must not be empty") },
        creator = input.primitive("creator")?.contentOrNull.orEmpty().trim().take(MAX_TITLE_CHARS),
        songCount = input.primitive("songCount")?.intOrNull?.coerceAtLeast(0),
        coverUrl = ModSongs.usableCover(mod, input as JsonObject)
    )

    private fun ModCollection.describe() = buildJsonObject {
        put("platform", platform)
        put("kind", kind.id)
        put("id", id)
        put("title", title)
        put("creator", creator)
        put("songCount", songCount)
        put("coverUrl", ModSongs.publicCover(coverUrl))
        put("editable", false)
        savedAt?.let { put("savedAt", it) }
    }

    private fun ModLyrics.describe() = buildJsonObject {
        put("lyric", lyric)
        put("translated", translated)
        put("romanized", romanized)
    }

    private companion object {
        const val PLATFORM_READS_PER_HOUR = 600
        const val MAX_SONGS = 5_000
        const val MAX_TITLE_CHARS = 200

        /** 编号会拼进请求里，只收平台真会给出的那些字符 */
        val COLLECTION_ID = Regex("[A-Za-z0-9_:-]{1,100}")
    }
}
