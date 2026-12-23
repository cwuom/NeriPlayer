package moe.ouom.neriplayer.mod.broker.data

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 下载的歌。模组看不到文件在哪里。下载和删除每次都由用户在应用的弹窗里点头 */
internal class DownloadOperations(
    private val downloads: ModDownloads,
    private val consent: ModConsent,
    private val attention: ModAttention,
    private val book: ModSongBook,
    private val songs: ModSongPicker,
    private val record: (modId: String, message: String) -> Unit
) {
    val all: Map<String, Operation> = mapOf(
        "downloads.list" to Operation(ModPermission.DownloadsRead) { _, input -> list(input) },
        "downloads.has" to Operation(ModPermission.DownloadsRead) { mod, input ->
            JsonArray(downloads.has(songs.pick(mod, input, ModPageRequest.MAX_LIMIT)).map(::JsonPrimitive))
        },
        "downloads.start" to Operation(ModPermission.DownloadsWrite) { mod, input ->
            JsonPrimitive(start(mod, songs.pick(mod, input, MAX_STARTS)))
        },
        "downloads.delete" to Operation(ModPermission.DownloadsWrite) { mod, input ->
            JsonPrimitive(delete(mod, songs.pick(mod, input, ModPageRequest.MAX_LIMIT)))
        }
    )

    private suspend fun list(input: JsonElement): JsonElement {
        val page = ModPageRequest(input)
        val found = downloads.list(input.primitive("query")?.contentOrNull.orEmpty().take(MAX_QUERY_CHARS), page.after, page.limit + 1)
        return page.answer(found.items, more = {
            put("songs", found.songs)
            put("sizeBytes", found.sizeBytes)
        }) {
            buildJsonObject {
                put("song", book.describe(it.song))
                put("sizeBytes", it.sizeBytes)
                put("format", it.format)
                put("downloadedAt", it.downloadedAt)
            }
        }
    }

    private suspend fun start(mod: InstalledMod, songs: List<SongItem>): Int {
        songs.firstOrNull { ModSongs.sourceOf(it) == ModSongs.SOURCE_LOCAL }?.let { throw IOException("${it.name} is already a file on the phone") }
        val missing = pickBy(songs, downloaded = false).ifEmpty { return 0 }
        attention.agree(mod, consent, ModConsentRequest(ModConsentAction.StartDownloads, missing))
        return downloads.start(missing).also { record(mod.id, "started the download of $it songs") }
    }

    private suspend fun delete(mod: InstalledMod, songs: List<SongItem>): Int {
        val present = pickBy(songs, downloaded = true).ifEmpty { return 0 }
        attention.agree(mod, consent, ModConsentRequest(ModConsentAction.DeleteDownloads, present))
        return downloads.delete(present).also { record(mod.id, "deleted $it downloaded songs") }
    }

    private suspend fun pickBy(songs: List<SongItem>, downloaded: Boolean): List<SongItem> {
        val different = songs.distinctBy(ModSongs::identity)
        val present = downloads.has(different)
        return different.filterIndexed { index, _ -> present[index] == downloaded }
    }

    private companion object {
        const val MAX_QUERY_CHARS = 200
        const val MAX_STARTS = 200
    }
}
