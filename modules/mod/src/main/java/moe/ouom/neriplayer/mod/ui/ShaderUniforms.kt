package moe.ouom.neriplayer.mod.ui

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull

/**
 * 着色器声明的 uniform 与模组给出的值
 *
 * RuntimeShader 对没有声明的名字和数量对不上的值都会直接抛异常，所以设置之前先按源码过滤一遍
 */
class ShaderUniforms(shader: String) {
    private val source = shader.replace(comment, " ")
    private val sizes: Map<String, Int> = declaration.findAll(source).associate { match ->
        match.groupValues[2] to (vectorSize.find(match.groupValues[1])?.value?.toInt() ?: 1)
    }

    /** `uniform shader` 声明的图，内容由应用提供 */
    val inputs: Set<String> = input.findAll(source).map { it.groupValues[1] }.toSet()

    fun declares(name: String): Boolean = name in sizes

    fun sizeOf(name: String): Int? = sizes[name]

    /** 数字、布尔、数字数组和 `#RRGGBB` / `#AARRGGBB` 颜色，都转成浮点数组；对不上声明的丢弃 */
    fun values(given: JsonObject?): Map<String, FloatArray> = given.orEmpty().mapNotNull { (name, value) ->
        val expected = sizes[name] ?: return@mapNotNull null
        floats(value, expected)?.takeIf { it.size == expected }?.let { name to it }
    }.toMap()

    private fun floats(value: JsonElement, expected: Int): FloatArray? = when (value) {
        is JsonArray -> value.map { (it as? JsonPrimitive)?.floatOrNull ?: return null }.toFloatArray()
        is JsonPrimitive -> value.floatOrNull?.let { floatArrayOf(it) }
            ?: value.booleanOrNull?.let { floatArrayOf(if (it) 1f else 0f) }
            ?: value.contentOrNull?.let { ModColors.parse(it) }?.let { ModColors.floats(it).copyOf(expected.coerceIn(3, 4)) }
        else -> null
    }

    private companion object {
        val comment = Regex("//[^\\n]*|/\\*[\\s\\S]*?\\*/")

        val input = Regex("\\buniform\\s+shader\\s+([A-Za-z_]\\w*)\\s*;")

        /** 只收浮点类；`shader` 类型的 uniform 由应用自己提供 */
        val declaration = Regex("\\buniform\\s+(float[234]?|half[234]?|vec[234])\\s+([A-Za-z_]\\w*)\\s*;")
        val vectorSize = Regex("[234]$")
    }
}

object ModColors {
    private val pattern = Regex("#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})")

    /** 返回 ARGB，格式不对时返回 null */
    fun parse(text: String): Int? {
        val digits = pattern.matchEntire(text.trim())?.groupValues?.get(1) ?: return null
        val value = digits.toLong(16)
        return (if (digits.length == 6) value or 0xFF000000L else value).toInt()
    }

    /** 顺序是红绿蓝透明度，与 AGSL 里 half4 的习惯一致 */
    fun floats(argb: Int): FloatArray = floatArrayOf(
        (argb ushr 16 and 0xFF) / 255f, (argb ushr 8 and 0xFF) / 255f, (argb and 0xFF) / 255f, (argb ushr 24) / 255f
    )
}
