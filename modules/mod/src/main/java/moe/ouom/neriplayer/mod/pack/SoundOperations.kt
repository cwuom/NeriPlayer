package moe.ouom.neriplayer.mod.pack

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.RateBudget
import moe.ouom.neriplayer.mod.broker.text
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 播放包里的短提示音。只能放自己带来的文件，也不能一直响个不停 */
internal class SoundOperations(private val device: ModDevice, now: () -> Long, private val read: (InstalledMod, String) -> ByteArray?) {
    private val plays = RateBudget(WINDOW_MILLIS, PLAYS, now)

    val all: Map<String, Operation> = mapOf("ui.sound" to Operation(ModPermission.Sound) { mod, input -> JsonPrimitive(play(mod, input)) })

    private suspend fun play(mod: InstalledMod, input: JsonElement): Boolean {
        val path = PackPaths.clean(input.text("path"))
        val volume = ((input as? JsonObject)?.get("volume") as? JsonPrimitive)?.floatOrNull ?: 1f
        if (volume !in 0f..1f) throw IOException("the volume must be between 0 and 1")
        if (PackPaths.extension(path) !in SOUNDS) throw IOException("'$path' is not a sound, use ${SOUNDS.joinToString()}")
        if (!plays.spend(mod.id, 1L)) return false
        return withContext(Dispatchers.IO) {
            val sound = read(mod, path) ?: throw IOException("there is no file '$path' in this mod")
            if (sound.size > MAX_BYTES) throw IOException("'$path' is too large for a short sound, at most ${MAX_BYTES / 1024} KB")
            device.sound(sound, volume)
        }
    }

    private companion object {
        val SOUNDS = setOf("ogg", "opus", "mp3", "m4a", "aac", "wav", "flac")
        const val MAX_BYTES = 1024 * 1024

        /** 10 秒里最多 10 次 */
        const val WINDOW_MILLIS = 10_000L
        const val PLAYS = 10L
    }
}
