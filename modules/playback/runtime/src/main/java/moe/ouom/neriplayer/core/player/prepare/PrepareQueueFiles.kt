package moe.ouom.neriplayer.core.player.prepare

import com.google.gson.Gson
import com.google.gson.JsonIOException
import com.google.gson.JsonParseException
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.io.writeUtf8Atomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import java.io.File
import java.io.IOException

/** 名单里做到第几首；[deferred] 是跳过去等网络的那几首在名单里的位置 */
internal data class PreparePosition(
    val next: Int = 0,
    val deferred: List<Int> = emptyList(),
    /** 之前几份名单里已经做完的 */
    val before: Int = 0,
    val failed: Int = 0
)

/**
 * 把排队的歌存在磁盘上，应用退出后接着做
 *
 * 名单可能有上千首，只在加歌时整份写一次；每做完一首只重写几十个字节的进度
 */
internal class PrepareQueueFiles(private val directory: File, private val gson: Gson) {
    private val list get() = File(directory, "songs.json")
    private val position get() = File(directory, "position")

    fun write(tasks: List<PrepareTask>, at: PreparePosition) = saving(orElse = ::clear) {
        // 先作废旧进度：写到一半退出时，宁可新名单从头检查一遍，也不能拿旧进度跳过新加的歌
        position.delete()
        list.writeUtf8Atomically { output ->
            val json = JsonWriter(output)
            json.beginArray()
            tasks.forEach { task ->
                json.beginObject()
                json.name(ITEMS).value(task.items.joinToString(" ") { it.name })
                json.name(SONG)
                gson.toJson(task.song, SongItem::class.java, json)
                json.endObject()
            }
            json.endArray()
            json.flush()
        }
        position.writeTextAtomically(at.encoded())
    }

    fun write(at: PreparePosition) {
        // 名单没存下时，单独留一份进度没有意义
        if (list.isFile) saving { position.writeTextAtomically(at.encoded()) }
    }

    fun clear() {
        position.delete()
        list.delete()
    }

    fun read(): Pair<List<PrepareTask>, PreparePosition> {
        if (!list.isFile) return emptyList<PrepareTask>() to PreparePosition()
        val tasks = try {
            JsonReader(list.bufferedReader()).use(::readTasks)
        } catch (error: IOException) {
            return damaged(error)
        } catch (error: JsonParseException) {
            return damaged(error)
        } catch (error: IllegalStateException) {
            return damaged(error)
        }
        return tasks to readPosition(tasks.size)
    }

    /** 进度读不出来，或者和名单对不上时，从头做 */
    private fun readPosition(count: Int): PreparePosition {
        val at = runCatching { position.readText().decoded() }.getOrNull()
        return at?.takeIf { it.fits(count) } ?: PreparePosition()
    }

    private fun PreparePosition.fits(count: Int): Boolean = next in 0..count && deferred.all { it in 0 until count }

    private fun readTasks(json: JsonReader): List<PrepareTask> = buildList {
        json.beginArray()
        while (json.hasNext()) {
            var song: SongItem? = null
            var items = emptySet<PrepareItem>()
            json.beginObject()
            while (json.hasNext()) {
                when (json.nextName()) {
                    // 新版本存下的项目，旧版本不认识就不做
                    ITEMS -> items = json.nextString().split(' ').mapNotNull { name -> PrepareItem.entries.firstOrNull { it.name == name } }.toSet()
                    SONG -> song = gson.fromJson(json, SongItem::class.java)
                    else -> json.skipValue()
                }
            }
            json.endObject()
            add(PrepareTask(song ?: throw IOException("A queued song is missing"), items))
        }
        json.endArray()
    }

    private fun damaged(error: Exception): Pair<List<PrepareTask>, PreparePosition> {
        NPLogger.w(TAG, "prepare queue is damaged", error)
        clear()
        return emptyList<PrepareTask>() to PreparePosition()
    }

    /** 存不下只影响重启以后能不能接着做 */
    private inline fun saving(orElse: () -> Unit = {}, write: () -> Unit) = try {
        write()
    } catch (error: IOException) {
        NPLogger.w(TAG, "prepare queue was not stored", error)
        orElse()
    } catch (error: JsonIOException) {
        // Gson 会把写不进去的错误换成自己的
        NPLogger.w(TAG, "prepare queue was not stored", error)
        orElse()
    }

    private fun PreparePosition.encoded() = listOf(next, before, failed, deferred.joinToString(",")).joinToString(" ")

    private fun String.decoded(): PreparePosition {
        val (next, before, failed, deferred) = split(' ')
        return PreparePosition(next.toInt(), deferred.split(',').filter(String::isNotEmpty).map(String::toInt), before.toInt(), failed.toInt())
    }

    private companion object {
        const val TAG = "SongPrepare"
        const val ITEMS = "items"
        const val SONG = "song"
    }
}
