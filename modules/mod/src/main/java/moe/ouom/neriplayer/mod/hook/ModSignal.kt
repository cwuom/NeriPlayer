package moe.ouom.neriplayer.mod.hook

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.broker.ModRepeat
import moe.ouom.neriplayer.mod.broker.describe
import moe.ouom.neriplayer.mod.manifest.ModHook

/** 声音从哪里出来。只说种类，不说设备的名字 */
enum class ModOutput(val id: String) {
    Speaker("speaker"), Wired("wired"), Bluetooth("bluetooth"), Usb("usb"), Other("other")
}

/** 只说种类，不说是哪一个 Wi-Fi */
enum class ModNetwork(val id: String) { Wifi("wifi"), Cellular("cellular"), Offline("offline") }

/** 定时停止的方式，[id] 是交给模组的名字 */
enum class ModTimer(val id: String) {
    Countdown("countdown"), CountdownThenSong("countdownThenSong"), Song("song"), Queue("queue")
}

/** 播放器和手机的一次变化。交给模组的样子只在这里写一遍，试运行用的也是它 */
sealed class ModSignal(val hook: ModHook) {
    internal abstract fun JsonObjectBuilder.write(book: ModSongBook)

    internal fun describe(book: ModSongBook): JsonObject = buildJsonObject { write(book) }

    /** 来源说了为什么不能放时用它的说法，否则是应用自己分的那三种 */
    data class Failed(val song: SongItem, val reason: ModFailure, val limit: PlaybackLimit? = null) : ModSignal(ModHook.PlayerError) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("song", book.describe(song))
            describe(limit ?: PlaybackLimit(PlaybackLimit.Kind.Refused, reason.id))
        }
    }

    data class Seeked(val song: SongItem, val positionMs: Long) : ModSignal(ModHook.PlayerSeeked) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("song", book.describe(song))
            put("positionMs", positionMs)
        }
    }

    data class Mode(val repeat: ModRepeat, val shuffle: Boolean, val speed: Float) : ModSignal(ModHook.PlayerMode) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("repeat", repeat.id)
            put("shuffle", shuffle)
            put("speed", speed.toString().toDouble())
        }
    }

    /** 真正在放的音质。[quality] 只有按档位给音频的来源才有，[level] 是模组自己的那一档，其他几项不知道时是 null */
    data class Quality(
        val song: SongItem, val quality: ModQuality?, val codec: String?, val bitrateKbps: Int?, val sampleRateHz: Int?, val bitDepth: Int?,
        val level: String? = null, val limit: PlaybackLimit? = null
    ) : ModSignal(ModHook.PlayerQuality) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("song", book.describe(song))
            put("quality", quality?.let { JsonPrimitive(it.id) } ?: JsonNull)
            put("codec", codec?.let(::JsonPrimitive) ?: JsonNull)
            put("bitrateKbps", bitrateKbps?.let(::JsonPrimitive) ?: JsonNull)
            put("sampleRateHz", sampleRateHz?.let(::JsonPrimitive) ?: JsonNull)
            put("bitDepth", bitDepth?.let(::JsonPrimitive) ?: JsonNull)
            put("level", level?.let(::JsonPrimitive) ?: JsonNull)
            describe(limit)
        }
    }

    data class Output(val output: ModOutput) : ModSignal(ModHook.OutputChanged) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("output", output.id)
        }
    }

    /** [volume] 0 到 100 */
    data class Volume(val volume: Int) : ModSignal(ModHook.VolumeChanged) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("volume", volume)
        }
    }

    /** [mode] 没有定时的时候是 null。[totalMs] 只有倒计时才有 */
    data class Timer(val mode: ModTimer?, val totalMs: Long) : ModSignal(ModHook.TimerChanged) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("mode", mode?.let { JsonPrimitive(it.id) } ?: JsonNull)
            put("totalMs", totalMs)
        }
    }

    data class Network(val network: ModNetwork, val metered: Boolean) : ModSignal(ModHook.NetworkChanged) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("network", network.id)
            put("metered", metered)
        }
    }

    data class Power(val charging: Boolean, val saver: Boolean) : ModSignal(ModHook.PowerChanged) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("charging", charging)
            put("saver", saver)
        }
    }

    data class Visible(val visible: Boolean) : ModSignal(ModHook.AppVisible) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("visible", visible)
        }
    }

    data class Theme(val dark: Boolean) : ModSignal(ModHook.AppTheme) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("dark", dark)
        }
    }

    /** 应用的进程重新启动了，[startedAt] 是启动的时刻 */
    data class Started(val startedAt: Long) : ModSignal(ModHook.AppStarted) {
        override fun JsonObjectBuilder.write(book: ModSongBook) {
            put("startedAt", startedAt)
        }
    }
}

fun ModManager.report(signal: ModSignal) = hooks.emit(signal.hook) { signal.describe(book) }

/** 应用每次启动只说一回，等 [inUse] 才送。这以后才装上或打开的模组不算赶上了这次启动 */
suspend fun ModManager.reportStart(inUse: suspend () -> Unit) {
    awaitLoaded()
    inUse()
    val signal = ModSignal.Started(startedAt)
    val payload = signal.describe(book)
    val ready = hooks.listeners(signal.hook)
    hooks.tell(ready, signal.hook, payload)
    // 刚更新过的还没说自己听什么，各等各的，谁启动得慢都不耽误别人
    coroutineScope {
        (starting - ready.toSet()).forEach { (modId, start) ->
            launch {
                start.join()
                hooks.tell(listOf(modId), signal.hook, payload)
            }
        }
    }
}
