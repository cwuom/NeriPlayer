package moe.ouom.neriplayer.mod.hook

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.broker.ModRepeat
import moe.ouom.neriplayer.mod.broker.describe
import moe.ouom.neriplayer.mod.manifest.ModHook

/** 单独试一个钩子或事件时交给它的内容，和平时应用给的是同样的格式 */
internal class HookSamples(
    private val book: ModSongBook, private val startedAt: Long, private val now: () -> Long = System::currentTimeMillis
) {
    /** [text] 是用户在试运行里写的，例如搜索的关键词 */
    fun of(hook: ModHook, playing: SongItem, text: String): JsonObject =
        signals(playing).find { it.hook == hook }?.describe(book) ?: question(hook, playing, text)

    private fun signals(playing: SongItem): List<ModSignal> = listOf(
        ModSignal.Failed(playing, ModFailure.Unavailable),
        ModSignal.Seeked(playing, playing.durationMs / 2),
        ModSignal.Mode(ModRepeat.All, shuffle = true, speed = 1f),
        ModSignal.Quality(playing, ModQuality.High, "MP3", bitrateKbps = 320, sampleRateHz = 44_100, bitDepth = null),
        ModSignal.Output(ModOutput.Bluetooth),
        ModSignal.Volume(50),
        ModSignal.Timer(ModTimer.Countdown, totalMs = 30 * 60_000L),
        ModSignal.Network(ModNetwork.Cellular, metered = true),
        ModSignal.Power(charging = false, saver = true),
        ModSignal.Visible(true),
        ModSignal.Theme(dark = true),
        ModSignal.Started(startedAt)
    )

    private fun question(hook: ModHook, playing: SongItem, text: String): JsonObject = build {
        val song = book.describe(playing)
        when (hook) {
            ModHook.TrackChanged, ModHook.StateChanged ->
                ModPlayerState(playing, playing = true, positionMs = 0L).describe(book).forEach { (name, value) -> put(name, value) }
            ModHook.SearchResults, ModHook.LoadPlaylist, ModHook.Recommendations -> list(hook, song, text)
            ModHook.SearchQuery -> {
                put("source", ModSongs.SOURCE_NETEASE)
                put("query", text)
            }
            ModHook.QueueChanged -> {
                put("size", 1)
                put("index", 0)
            }
            ModHook.ArrangeQueue -> {
                putJsonArray("songs") { add(song) }
                put("index", 0)
            }
            ModHook.LibraryChanged -> Unit
            else -> {
                put("song", song)
                aboutSong(hook, song, playing.durationMs, text)
            }
        }
    }

    private fun JsonObjectBuilder.list(hook: ModHook, song: JsonObject, text: String) {
        put("source", ModSongs.SOURCE_NETEASE)
        when (hook) {
            ModHook.SearchResults -> put("query", text)
            ModHook.LoadPlaylist -> {
                put("id", "1")
                put("title", "Sample")
            }
            else -> {
                put("section", "trending")
                put("type", "songs")
            }
        }
        putJsonArray("items") { add(song) }
    }

    private fun JsonObjectBuilder.aboutSong(hook: ModHook, song: JsonObject, durationMs: Long, text: String) {
        when (hook) {
            ModHook.TrackFinished -> {
                put("playedMs", durationMs)
                put("completed", true)
            }
            ModHook.TrackCompleted -> put("durationMs", durationMs)
            ModHook.ResolvePlayback -> {
                put("quality", "high")
                put("reason", "play")
            }
            ModHook.LoadLyrics -> {
                put("kind", "original")
                put("lyric", text.ifBlank { SAMPLE_LYRIC })
            }
            ModHook.BeforeNext -> put("next", song)
            ModHook.LyricLine, ModHook.LyricWord -> line()
            ModHook.AudioAnalysis -> analysis(durationMs)
            ModHook.FavoriteChanged -> put("favorite", true)
            else -> aboutPlaying(hook, song, text)
        }
    }

    private fun JsonObjectBuilder.aboutPlaying(hook: ModHook, song: JsonObject, text: String) {
        when (hook) {
            ModHook.QueueEnding -> put("size", 1)
            ModHook.ChooseQuality -> {
                put("quality", ModQuality.High.id)
                put("network", ModNetwork.Cellular.id)
            }
            ModHook.RecoverPlayback -> {
                put("reason", ModFailure.Unavailable.id)
                put("attempt", 1)
            }
            ModHook.PlaybackLimited -> {
                put("kind", PlaybackLimit.Kind.Preview.id)
                describe(PlaybackLimit(PlaybackLimit.Kind.Preview, "member", "Sample", ModPreview(startMs = 0L, endMs = 30_000L)))
            }
            ModHook.NotificationText -> {
                put("line", "Hello world")
                put("translation", "你好，世界")
                put("output", ModOutput.Bluetooth.id)
            }
            ModHook.ShareText -> {
                put("text", text.ifBlank { song["title"]?.jsonPrimitive?.content.orEmpty() })
                put("url", "https://example.com/song")
            }
            else -> Unit
        }
    }

    private fun JsonObjectBuilder.line() {
        put("index", 0)
        put("text", "Hello world")
        put("translation", "你好，世界")
        put("startMs", 0)
        put("endMs", 2 * WORD_MILLIS)
        putJsonArray("words") {
            listOf("Hello ", "world").forEachIndexed { index, word ->
                addJsonObject {
                    put("text", word)
                    put("startMs", index * WORD_MILLIS)
                    put("endMs", (index + 1) * WORD_MILLIS)
                }
            }
        }
        put("playing", true)
        put("positionMs", 0)
        put("speed", 1)
        put("sentAt", now())
    }

    private fun JsonObjectBuilder.analysis(durationMs: Long) {
        put("bpm", 120)
        putJsonArray("climaxes") {
            addJsonObject {
                put("startMs", durationMs / 3)
                put("endMs", durationMs / 2)
            }
        }
        putJsonArray("moods") {
            addJsonObject {
                put("name", "bright")
                put("share", 1)
                put("energy", 0.7)
                put("brightness", 0.8)
            }
        }
        putJsonArray("tags") {}
    }

    private companion object {
        const val WORD_MILLIS = 500L
        const val SAMPLE_LYRIC = "[00:01.00]Hello\n[00:05.00]World"

        fun build(content: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(content)
    }
}
