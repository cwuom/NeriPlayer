package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.haptic.HapticReader
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration
import moe.ouom.neriplayer.mod.manifest.ModPermission

/** 震动和媒体音量。写错的模组不会让手机震个不停，也不会让声音突然变得很响 */
internal class DeviceOperations(
    private val device: ModDevice, now: () -> Long, private val record: (modId: String, message: String) -> Unit
) {
    private val vibrations = RateBudget(VIBRATION_WINDOW_MILLIS, VIBRATION_LIMIT_MILLIS, now)
    private val changes = RateBudget(SECOND, CHANGES_PER_SECOND, now)
    private val rises = RateBudget(SECOND, 1L, now)

    val all: Map<String, Operation> = mapOf(
        "ui.vibrate" to Operation(ModPermission.Vibrate) { mod, input ->
            JsonPrimitive(vibrate(mod.id, HapticReader.read((input as? JsonObject)?.get("pattern"))))
        },
        // 只是看看手机的本事，不用问用户，不然一打开页面就要弹出询问
        "ui.haptics" to Operation(null) { _, _ -> haptics(device.haptics()) },
        "player.volume" to Operation(ModPermission.Volume) { _, _ -> JsonPrimitive(device.volume().share()) },
        "player.setVolume" to Operation(ModPermission.Volume) { mod, input ->
            val value = input.decimal("value")
            if (value !in 0f..1f) throw IOException("the volume must be between 0 and 1")
            JsonPrimitive(setVolume(mod.id, value).share())
        }
    )

    private fun vibrate(modId: String, vibration: ModVibration): Boolean =
        vibrations.spend(modId, HapticReader.buzz(vibration)) && device.vibrate(vibration)

    private fun haptics(phone: ModHaptics): JsonElement = buildJsonObject {
        put("on", phone.on)
        put("strength", phone.strength)
        put("curve", phone.curve)
        put("tuned", JsonArray(phone.tuned.map { JsonPrimitive(it.id) }))
    }

    /** 调低随时都行，调高每秒一次、每次一小格，全部模组合在一起算。返回调完以后的音量，没有调动时就是原来的 */
    @Synchronized
    private fun setVolume(modId: String, value: Float): ModVolume {
        val current = device.volume()
        val wanted = (value * current.max).roundToInt()
        if (wanted == current.level || !changes.spend(modId, 1L)) return current
        if (wanted > current.level && !rises.spend(EVERYONE, 1L)) return current
        device.setVolume(wanted.coerceAtMost(current.level + (current.max / RISE_PARTS).coerceAtLeast(1)))
        return device.volume().also { record(modId, "volume ${current.share()} -> ${it.share()}") }
    }

    private fun ModVolume.share(): Double = if (max <= 0) 0.0 else (level * 1000.0 / max).roundToInt() / 1000.0

    private companion object {
        const val SECOND = 1_000L
        const val CHANGES_PER_SECOND = 10L
        const val EVERYONE = ""

        /** 一次最多调高十分之一，刻度少的手机是一格 */
        const val RISE_PARTS = 10

        /** 10 秒里最多震 3 秒 */
        const val VIBRATION_WINDOW_MILLIS = 10_000L
        const val VIBRATION_LIMIT_MILLIS = 3_000L
    }
}

/** 每个模组在 [windowMillis] 里最多用掉 [limit] */
internal class RateBudget(private val windowMillis: Long, private val limit: Long, private val now: () -> Long) {
    private class Spent(val at: Long, val cost: Long)

    private val spent = HashMap<String, ArrayDeque<Spent>>()

    @Synchronized
    fun spend(owner: String, cost: Long): Boolean {
        val time = now()
        val recent = spent.getOrPut(owner, ::ArrayDeque)
        // 手机的时间可能被往回拨，那时以前的都不算
        recent.removeAll { time - it.at !in 0L until windowMillis }
        if (recent.sumOf(Spent::cost) + cost > limit) return false
        recent += Spent(time, cost)
        return true
    }
}
