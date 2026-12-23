package moe.ouom.neriplayer.mod.haptic

import java.io.IOException
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** 读懂模组写的震动，写错时说清楚是哪里 */
object HapticReader {
    private const val MAX_PARTS = 16
    private const val MAX_BUZZ_MILLIS = 1_000L

    /** 连同中间的停顿 */
    private const val MAX_LENGTH_MILLIS = 2_000L
    private const val SHORTEST_MILLIS = 15L

    /** 再轻就感觉不到了 */
    private const val WEAKEST = 0.05f
    private const val PLAIN_SHARPNESS = 0.5f

    /** 由几下拼成的现成触感 */
    private val sequences: Map<String, List<HapticTouch>> = mapOf(
        "confirm" to listOf(HapticTouch(HapticFeel.Click, 0.5f), HapticTouch(HapticFeel.Click, 1f, 80L)),
        "double" to listOf(HapticTouch(HapticFeel.Click), HapticTouch(HapticFeel.Click, 1f, 90L)),
        "reject" to listOf(HapticTouch(HapticFeel.Heavy), HapticTouch(HapticFeel.Heavy, 1f, 70L), HapticTouch(HapticFeel.Heavy, 0.6f, 70L)),
        "heartbeat" to listOf(HapticTouch(HapticFeel.Thud), HapticTouch(HapticFeel.Thud, 0.6f, 120L)),
        "bounce" to listOf(
            HapticTouch(HapticFeel.Click), HapticTouch(HapticFeel.Click, 0.75f, 170L), HapticTouch(HapticFeel.Click, 0.55f, 120L),
            HapticTouch(HapticFeel.Click, 0.4f, 80L), HapticTouch(HapticFeel.Click, 0.25f, 50L)
        ),
        "ripple" to List(6) { HapticTouch(HapticFeel.Tick, 1f - it * 0.15f, if (it == 0) 0L else 35L) },
        "charge" to listOf(HapticTouch(HapticFeel.Swell), HapticTouch(HapticFeel.Heavy, 1f, 20L)),
        "knock" to List(3) { HapticTouch(HapticFeel.Heavy, 0.9f, if (it == 0) 0L else 130L) }
    )

    /** 模组能写的全部名字 */
    val names: List<String> = HapticFeel.entries.map(HapticFeel::id) + sequences.keys

    fun read(value: JsonElement?): ModVibration = when (value) {
        is JsonObject -> if ("curve" in value) curve(value["curve"]) else touches(listOf(value))
        is JsonArray -> if (value.isNotEmpty() && value.all { it.number() != null }) pattern(value) else touches(value)
        is JsonPrimitive -> if (value.isString) touches(listOf(value)) else pattern(listOf(value))
        null -> throw unknown()
    }

    /** 算在“震了多久”里的毫秒数，停顿不算 */
    fun buzz(vibration: ModVibration): Long = when (vibration) {
        is ModVibration.Pattern -> vibration.millis.filterIndexed { index, _ -> index % 2 == 0 }.sum().coerceAtLeast(SHORTEST_MILLIS)
        is ModVibration.Touches -> vibration.touches.sumOf { it.feel.millis.coerceAtLeast(SHORTEST_MILLIS) }
        is ModVibration.Curve -> vibration.points.sumOf(HapticPoint::millis).coerceAtLeast(SHORTEST_MILLIS)
    }

    private fun length(vibration: ModVibration): Long = when (vibration) {
        is ModVibration.Pattern -> vibration.millis.sum()
        is ModVibration.Touches -> vibration.touches.sumOf { it.feel.millis + it.pauseMillis }
        is ModVibration.Curve -> vibration.points.sumOf(HapticPoint::millis)
    }

    private fun pattern(parts: List<JsonElement>): ModVibration {
        val millis = parts.map { it.millis() ?: throw unknown() }
        if (millis.min() <= 0L) throw IOException("every part of a vibration takes at least 1 ms")
        return ModVibration.Pattern(millis).limited(millis.size)
    }

    private fun touches(parts: List<JsonElement>): ModVibration =
        ModVibration.Touches(parts.flatMap(::touch)).let { it.limited(it.touches.size) }

    private fun touch(value: JsonElement): List<HapticTouch> {
        val name = when (value) {
            is JsonPrimitive -> value.takeIf { it.isString }?.content
            is JsonObject -> (value["feel"] as? JsonPrimitive)?.content
            is JsonArray -> null
        } ?: throw unknown()
        val touches = sequences[name] ?: listOf(HapticTouch(HapticFeel.entries.firstOrNull { it.id == name } ?: throw unknown(name)))
        val fields = value as? JsonObject ?: return touches
        val strength = fields.share("strength", 1f)
        val pause = if ("after" in fields) fields["after"].millis() ?: -1L else 0L
        if (pause < 0L) throw IOException("after is how many ms to wait first, 0 or more")
        return touches.mapIndexed { index, touch ->
            touch.copy(strength = (touch.strength * strength).coerceAtLeast(WEAKEST), pauseMillis = touch.pauseMillis + if (index == 0) pause else 0L)
        }
    }

    private fun curve(value: JsonElement?): ModVibration {
        val points = (value as? JsonArray).orEmpty().map { point ->
            val fields = point as? JsonObject ?: throw IOException("a curve is a list of { strength, sharpness, ms }")
            val millis = fields["ms"].millis() ?: 0L
            if (millis < HAPTIC_STEP_MILLIS) throw IOException("every point of a curve takes at least $HAPTIC_STEP_MILLIS ms")
            HapticPoint(fields.share("strength", null), fields.share("sharpness", PLAIN_SHARPNESS), millis)
        }
        return ModVibration.Curve(points).limited(points.size)
    }

    private fun ModVibration.limited(parts: Int): ModVibration {
        if (parts !in 1..MAX_PARTS || buzz(this) > MAX_BUZZ_MILLIS || length(this) > MAX_LENGTH_MILLIS) {
            throw IOException("a vibration has up to $MAX_PARTS parts and $MAX_BUZZ_MILLIS ms, $MAX_LENGTH_MILLIS ms with its pauses")
        }
        return this
    }

    private fun JsonObject.share(key: String, missing: Float?): Float {
        val value = this[key].number(or = missing?.toDouble())
        if (value == null || value !in 0.0..1.0) throw IOException("$key must be between 0 and 1")
        return value.toFloat()
    }

    /** 太长的都当作刚好超出上限，不然几个加在一起会溢出，看上去反而很短 */
    private fun JsonElement?.millis(): Long? = number()?.roundToLong()?.coerceAtMost(MAX_LENGTH_MILLIS + 1)

    /** 没有写时是 [or] */
    private fun JsonElement?.number(or: Double? = null): Double? =
        if (this == null) or else (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf(Double::isFinite)

    private fun unknown(name: String? = null) = IOException(
        if (name == null) "a vibration is a name, a length in ms, a list or { curve }" else "unknown vibration: ${name.take(32)}. Use one of ${names.joinToString()}"
    )
}
