package moe.ouom.neriplayer.kmp.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 接口随时会多字段、换类型，解析一律宽松：取不到就是 null，不抛异常 */
internal val LenientJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = false
    explicitNulls = false
}

internal fun parseJsonObject(text: String): JsonObject =
    runCatching { LenientJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
        ?: throw NeriException(ErrorKind.BAD_RESPONSE, "响应不是 JSON 对象 (${text.length} 字符)")

internal operator fun JsonElement?.get(key: String): JsonElement? =
    (this as? JsonObject)?.get(key)?.takeIf { it !is JsonNull }

internal fun JsonElement?.path(vararg keys: String): JsonElement? =
    keys.fold(this) { element, key -> element[key] }

internal fun JsonElement?.list(key: String): List<JsonElement> = this[key].items()

internal fun JsonElement?.items(): List<JsonElement> = (this as? JsonArray).orEmpty()

internal fun JsonElement?.asText(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

internal fun JsonElement?.string(key: String): String? = this[key].asText()

internal fun JsonElement?.long(key: String): Long? =
    this[key].asText()?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

internal fun JsonElement?.int(key: String): Int? = long(key)?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()

internal fun JsonElement?.bool(key: String): Boolean = when (this[key].asText()?.lowercase()) {
    "true", "1" -> true
    else -> false
}
