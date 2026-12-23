package moe.ouom.neriplayer.mod.broker.data

import java.io.IOException
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 收听记录，只能读
 *
 * 同一时间只算一份汇总，几个模组一起来也不会把数据库占满。试运行时给的是编出来的记录
 */
internal class HistoryOperations(
    private val history: ModHistory,
    private val book: ModSongBook,
    private val songs: ModSongPicker,
    private val clock: () -> Clock,
    now: () -> Long
) {
    private val quota = ModQuota(READS_PER_HOUR, "history reads", now)
    private val turn = Mutex()

    val all: Map<String, Operation> = mapOf(
        "history.summary" to read { _, input -> summary(query(input)).describe() },
        "history.records" to paged(ModHistory::records) { it.describe() },
        "history.songs" to paged(ModHistory::songs) { it.describe() },
        "history.artists" to paged(ModHistory::artists) { it.describe() },
        "history.albums" to paged(ModHistory::albums) { it.describe() },
        "history.days" to paged(ModHistory::days) { it.describe() },
        "history.of" to read { mod, input ->
            JsonArray(of(songs.pick(mod, input, ModPageRequest.MAX_LIMIT)).map { plays ->
                plays?.let { buildJsonObject { describe(it) } } ?: JsonNull
            })
        }
    )

    private fun read(answer: suspend ModHistory.(InstalledMod, JsonElement) -> JsonElement) =
        Operation(ModPermission.HistoryRead) { mod, input ->
            quota.take(mod.id)
            val source = if (currentCoroutineContext()[ModRehearsal] != null) SampleHistory(LocalDate.now(clock())) else history
            turn.withLock { source.answer(mod, input) }
        }

    private fun <T> paged(load: suspend ModHistory.(ModHistoryQuery) -> List<T>, describe: (T) -> JsonObject) = read { _, input ->
        val page = ModPageRequest(input)
        page.answer(load(query(input).copy(after = page.after, limit = page.limit + 1)), describe = describe)
    }

    private fun query(input: JsonElement): ModHistoryQuery {
        val today = LocalDate.now(clock())
        val days = input.wholeOrNull("days", 1, MAX_DAYS)
        val from = days?.let { today.minusDays(it - 1L) } ?: date(input, "from")
        val to = if (days == null) date(input, "to") else null
        if (from != null && to != null && from > to) throw IOException("from must not be later than to")
        return input.primitive("sort")?.contentOrNull?.let { ModHistoryQuery(from, to, order(it)) } ?: ModHistoryQuery(from, to)
    }

    private fun order(sort: String): ModHistoryOrder = ModHistoryOrder.find(sort)
        ?: throw IOException("unknown sort: $sort, use one of ${ModHistoryOrder.entries.joinToString { it.id }}")

    private fun date(input: JsonElement, name: String): LocalDate? {
        val text = input.primitive(name)?.contentOrNull ?: return null
        return try {
            LocalDate.parse(text)
        } catch (_: DateTimeException) {
            throw IOException("$name must look like '2026-12-23'")
        }
    }

    private fun ModPlayedSong.describe() = buildJsonObject {
        day?.let { put("day", it) }
        put("song", book.describe(song))
        describe(plays)
    }

    private companion object {
        const val READS_PER_HOUR = 1_200
        const val MAX_DAYS = 36_600
    }
}

private fun JsonObjectBuilder.describe(plays: ModPlays) {
    put("plays", plays.count)
    put("listenMs", plays.listenMs)
    put("firstAt", plays.firstAt.takeIf { it > 0L })
    put("lastAt", plays.lastAt.takeIf { it > 0L })
}

private fun ModPlayedGroup.describe() = buildJsonObject {
    put("name", name)
    put("songs", songs)
    put("plays", plays)
    put("listenMs", listenMs)
    put("coverUrl", ModSongs.publicCover(coverUrl))
}

private fun ModPlayedDay.describe() = buildJsonObject {
    put("day", day)
    put("songs", songs)
    put("plays", plays)
    put("listenMs", listenMs)
}

private fun ModHistorySummary.describe() = buildJsonObject {
    put("songs", songs)
    put("artists", artists)
    put("albums", albums)
    put("plays", plays)
    put("listenMs", listenMs)
    put("activeDays", activeDays)
    put("firstAt", firstAt)
    put("weekdays", JsonArray(weekdays.map(::JsonPrimitive)))
    put("hours", JsonArray(hours.map(::JsonPrimitive)))
    put("undated", undated)
}
