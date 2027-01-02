package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException

/**
 * 自动预处理看过哪些歌。没有它，每次都要重新取一遍几千首歌的歌词，才知道哪些已经算好
 *
 * 一首一行，同一首后写的算数。写到一半断掉的那行读不出来，最多多看一次。
 * 每一项后面跟着算它的版本，模型或算法换了以后会重做。不是和这一行同一天算好的，再跟着它自己的日子
 */
internal class AutoPrepareLog(
    private val file: File,
    /** 这一项的结果存满以后删到了哪一天，那天和更早做的可能已经不在了；没有删过时为空 */
    private val evictedUntilDay: (PrepareItem) -> Long? = { null }
) {
    private class Result(val version: String, val day: Long)

    /** [day] 是最近一次做这首歌的日子，前面算好的几项可能更早 */
    private class Entry(val items: Map<PrepareItem, Result>, val day: Long, val failed: Boolean)

    private val entries: LinkedHashMap<String, Entry> by lazy(LazyThreadSafetyMode.NONE) { read() }

    /** 还要做的几项。做不了的那些过几天再试，可能只是当时网络不好 */
    @Synchronized
    fun missing(song: String, wanted: Map<PrepareItem, String>, today: Long): Map<PrepareItem, String> {
        val entry = entries[song] ?: return wanted
        if (entry.failed && today - entry.day !in 0 until RETRY_DAYS) return wanted
        return wanted.filter { (item, version) ->
            val result = entry.items[item]
            result?.version != version || evicted(item, result.day, today)
        }
    }

    /** 今天刚算好的不再算，删到今天时等明天 */
    private fun evicted(item: PrepareItem, day: Long, today: Long): Boolean = day < today && day <= (evictedUntilDay(item) ?: Long.MIN_VALUE)

    @Synchronized
    fun remember(song: String, items: Map<PrepareItem, String>, today: Long, failed: Boolean) {
        val before = entries.remove(song)?.takeUnless { it.failed }?.items.orEmpty()
        store(song, Entry(before + items.mapValues { Result(it.value, today) }, today, failed))
    }

    /** 这一项的结果坏了，已经删掉；下次轮到时只重做它 */
    @Synchronized
    fun forget(song: String, item: PrepareItem) {
        val before = entries[song]?.takeIf { item in it.items } ?: return
        store(song, Entry(before.items - item, before.day, before.failed))
    }

    private fun store(song: String, entry: Entry) {
        entries[song] = entry
        saving {
            file.parentFile?.mkdirs()
            // 上次写到一半断在行中间时，另起一行，不和它连在一起
            file.appendText("\n" + entry.encoded(song))
        }
        written.value++
    }

    @Synchronized
    fun handledOn(day: Long): Int = entries.values.count { it.day == day }

    private val written = MutableStateFlow(0)

    /** 做好了多少首，又记下一首时会变 */
    val prepared: Flow<Int> = written.map { countPrepared() }.distinctUntilChanged()

    @Synchronized
    private fun countPrepared(): Int = entries.values.count { !it.failed && it.items.isNotEmpty() }

    private fun read(): LinkedHashMap<String, Entry> {
        val found = LinkedHashMap<String, Entry>()
        val lines = try {
            if (file.isFile) file.readLines() else emptyList()
        } catch (error: IOException) {
            NPLogger.w(TAG, "automatic preparation log is unreadable", error)
            emptyList()
        }
        lines.forEach { line ->
            val parts = line.split(' ')
            val day = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size == COLUMNS && day != null) {
                found.remove(parts[0])
                found[parts[0]] = Entry(parts[3].items(day), day, failed = parts[2] == FAILED)
            }
        }
        if (lines.size > found.size + SPARE_LINES || found.size > MAX_ENTRIES) compact(found)
        return found
    }

    private fun compact(found: LinkedHashMap<String, Entry>) {
        found.keys.take((found.size - MAX_ENTRIES).coerceAtLeast(0)).forEach(found::remove)
        saving { file.writeTextAtomically(found.entries.joinToString("\n") { (song, entry) -> entry.encoded(song) }) }
    }

    private fun Entry.encoded(song: String): String {
        val results = items.entries.joinToString(",") { (item, result) ->
            listOfNotNull(item, result.version, result.day.takeIf { it != day }).joinToString(MARK)
        }
        return listOf(song, day, if (failed) FAILED else DONE, results).joinToString(" ")
    }

    private fun String.items(day: Long): Map<PrepareItem, Result> = split(',').mapNotNull { stored ->
        val parts = stored.split(MARK)
        val item = PrepareItem.entries.firstOrNull { it.name == parts[0] }
        item?.let { it to Result(parts.getOrElse(1) { "" }, parts.getOrNull(2)?.toLongOrNull() ?: day) }
    }.toMap()

    /** 存不下时只是下次再看一遍 */
    private inline fun saving(write: () -> Unit) = try {
        write()
    } catch (error: IOException) {
        NPLogger.w(TAG, "automatic preparation log was not stored", error)
    }

    private companion object {
        const val TAG = "SongPrepare"
        const val DONE = "done"
        const val FAILED = "failed"
        const val COLUMNS = 4
        const val MARK = "@"
        const val RETRY_DAYS = 7L
        const val MAX_ENTRIES = 10_000
        const val SPARE_LINES = 1_000
    }
}
