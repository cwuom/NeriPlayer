package moe.ouom.neriplayer.mod.hook

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModHook

class SungWord(val text: String, val startMs: Long, val endMs: Long)

/**
 * 正在唱的一行。[index] 是第几行，还没开始唱时是 -1，这时 [text] 是空的
 *
 * 时间都是歌曲里的位置，用户调过的歌词偏移已经算进去
 */
class SungLine(
    val index: Int, val text: String, val translation: String?, val startMs: Long, val endMs: Long, val words: List<SungWord>
)

/** 一段高潮，[startMs] 到 [endMs] */
class ClimaxSpan(val startMs: Long, val endMs: Long)

/** [energy] 0 沉静 1 亢奋，[brightness] 0 低落 1 明快，[share] 是这种情绪占多少 */
class MoodPart(val name: String, val share: Float, val energy: Float, val brightness: Float)

class SongAnalysis(val bpm: Int?, val climaxes: List<ClimaxSpan>, val moods: List<MoodPart>, val tags: List<String>)

/** 一首歌自己放到了结尾，手动切歌不算 */
fun ModManager.reportCompleted(song: SongItem) = hooks.emit(ModHook.TrackCompleted) {
    buildJsonObject {
        put("song", book.describe(song))
        put("durationMs", song.durationMs)
    }
}

fun ModManager.reportQueue(size: Int, index: Int) = hooks.emit(ModHook.QueueChanged) {
    buildJsonObject {
        put("size", size)
        put("index", index)
    }
}

fun ModManager.reportLibrary() = hooks.emit(ModHook.LibraryChanged) { JsonObject(emptyMap()) }

fun ModManager.reportFavorite(song: SongItem, favorite: Boolean) = hooks.emit(ModHook.FavoriteChanged) {
    buildJsonObject {
        put("song", book.describe(song))
        put("favorite", favorite)
    }
}

/**
 * 每行只送一次，逐字的时刻由脚本那边自己数，不为每个字跨一次进程
 *
 * [positionMs] 是 [sentAt] 那一刻的播放位置，路上花掉的时间脚本自己扣
 */
fun ModManager.reportLine(song: SongItem, line: SungLine, playing: Boolean, positionMs: Long, speed: Float, sentAt: Long) {
    if (!hooks.isActive(ModHook.LyricLine) && !hooks.isActive(ModHook.LyricWord)) return
    val payload = buildJsonObject {
        put("song", book.describe(song))
        put("index", line.index)
        put("text", line.text)
        put("translation", line.translation?.let(::JsonPrimitive) ?: JsonNull)
        put("startMs", line.startMs)
        put("endMs", line.endMs)
        put("words", JsonArray(line.words.map { it.describe() }))
        put("playing", playing)
        put("positionMs", positionMs)
        put("speed", speed.toString().toDouble())
        put("sentAt", sentAt)
    }
    hooks.emit(ModHook.LyricLine) { payload }
    hooks.emit(ModHook.LyricWord) { payload }
}

private fun SungWord.describe() = buildJsonObject {
    put("text", text)
    put("startMs", startMs)
    put("endMs", endMs)
}

fun ModManager.reportAnalysis(song: SongItem, analysis: SongAnalysis) = hooks.emit(ModHook.AudioAnalysis) {
    buildJsonObject {
        put("song", book.describe(song))
        put("bpm", analysis.bpm?.let(::JsonPrimitive) ?: JsonNull)
        put("climaxes", JsonArray(analysis.climaxes.map {
            buildJsonObject {
                put("startMs", it.startMs)
                put("endMs", it.endMs)
            }
        }))
        put("moods", JsonArray(analysis.moods.map {
            buildJsonObject {
                put("name", it.name)
                put("share", it.share.toString().toDouble())
                put("energy", it.energy.toString().toDouble())
                put("brightness", it.brightness.toString().toDouble())
            }
        }))
        put("tags", JsonArray(analysis.tags.map(::JsonPrimitive)))
    }
}
