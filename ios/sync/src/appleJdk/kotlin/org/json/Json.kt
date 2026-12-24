@file:Suppress("PackageDirectoryMismatch")

package org.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class JSONException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** 取值规则和安卓自带的一致：opt 开头的取不到就给默认值，get 开头的取不到就抛错 */
class JSONObject() {
    internal val values = LinkedHashMap<String, Any>()

    constructor(text: String) : this() {
        val root = parse(text) as? JsonObject ?: throw JSONException("not a JSON object")
        fill(root)
    }

    constructor(map: Map<*, *>) : this() {
        map.forEach { (name, value) -> put(name.toString(), value) }
    }

    internal constructor(source: JsonObject) : this() { fill(source) }

    private fun fill(source: JsonObject) = source.forEach { (name, value) -> values[name] = value.toValue() }

    fun length(): Int = values.size
    fun has(name: String): Boolean = name in values
    fun isNull(name: String): Boolean = values[name].let { it == null || it === NULL }
    fun keys(): Iterator<String> = values.keys.iterator()
    fun names(): JSONArray? = if (values.isEmpty()) null else JSONArray(values.keys)
    fun remove(name: String): Any? = values.remove(name)

    fun put(name: String, value: Any?): JSONObject = apply { if (value == null) values.remove(name) else values[name] = wrap(value) }
    fun putOpt(name: String?, value: Any?): JSONObject = apply { if (name != null && value != null) put(name, value) }

    fun opt(name: String?): Any? = values[name]
    fun optString(name: String?, fallback: String = ""): String = opt(name)?.toString() ?: fallback
    fun optInt(name: String?, fallback: Int = 0): Int = opt(name).asNumber()?.toInt() ?: fallback
    fun optLong(name: String?, fallback: Long = 0L): Long = opt(name).asLong() ?: fallback
    fun optDouble(name: String?, fallback: Double = Double.NaN): Double = opt(name).asNumber()?.toDouble() ?: fallback
    fun optBoolean(name: String?, fallback: Boolean = false): Boolean = opt(name).asBoolean() ?: fallback
    fun optJSONObject(name: String?): JSONObject? = opt(name) as? JSONObject
    fun optJSONArray(name: String?): JSONArray? = opt(name) as? JSONArray

    fun get(name: String): Any = values[name] ?: throw missing(name)
    fun getString(name: String): String = get(name).toString()
    fun getInt(name: String): Int = get(name).asNumber()?.toInt() ?: throw missing(name)
    fun getLong(name: String): Long = get(name).asLong() ?: throw missing(name)
    fun getDouble(name: String): Double = get(name).asNumber()?.toDouble() ?: throw missing(name)
    fun getBoolean(name: String): Boolean = get(name).asBoolean() ?: throw missing(name)
    fun getJSONObject(name: String): JSONObject = optJSONObject(name) ?: throw missing(name)
    fun getJSONArray(name: String): JSONArray = optJSONArray(name) ?: throw missing(name)

    override fun toString(): String = toElement().toString()

    companion object {
        val NULL: Any = object { override fun toString() = "null" }
        private fun missing(name: String) = JSONException("No usable value for $name")
    }
}

class JSONArray() {
    internal val values = ArrayList<Any>()

    constructor(text: String) : this() {
        val root = parse(text) as? JsonArray ?: throw JSONException("not a JSON array")
        root.mapTo(values) { it.toValue() }
    }

    constructor(items: Collection<*>) : this() { items.mapTo(values) { wrap(it) } }

    internal constructor(source: JsonArray) : this() { source.mapTo(values) { it.toValue() } }

    fun length(): Int = values.size
    fun remove(index: Int): Any? = if (index in values.indices) values.removeAt(index) else null
    fun put(value: Any?): JSONArray = apply { values += wrap(value) }
    fun isNull(index: Int): Boolean = opt(index).let { it == null || it === JSONObject.NULL }

    fun opt(index: Int): Any? = values.getOrNull(index)
    fun optString(index: Int, fallback: String = ""): String = opt(index)?.toString() ?: fallback
    fun optInt(index: Int, fallback: Int = 0): Int = opt(index).asNumber()?.toInt() ?: fallback
    fun optLong(index: Int, fallback: Long = 0L): Long = opt(index).asLong() ?: fallback
    fun optDouble(index: Int, fallback: Double = Double.NaN): Double = opt(index).asNumber()?.toDouble() ?: fallback
    fun optBoolean(index: Int, fallback: Boolean = false): Boolean = opt(index).asBoolean() ?: fallback
    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject
    fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray

    fun get(index: Int): Any = opt(index) ?: throw JSONException("Index $index out of range")
    fun getString(index: Int): String = get(index).toString()
    fun getInt(index: Int): Int = get(index).asNumber()?.toInt() ?: throw JSONException("No usable value at $index")
    fun getLong(index: Int): Long = get(index).asLong() ?: throw JSONException("No usable value at $index")
    fun getJSONObject(index: Int): JSONObject = optJSONObject(index) ?: throw JSONException("No object at $index")
    fun getJSONArray(index: Int): JSONArray = optJSONArray(index) ?: throw JSONException("No array at $index")

    override fun toString(): String = toElement().toString()
}

/** 读出一段文本里的第一个值，类型由内容决定 */
class JSONTokener(private val text: String) {
    fun nextValue(): Any = parse(text).toValue()
}

private val lenient = Json { isLenient = true; allowTrailingComma = true }

private fun parse(text: String): JsonElement = try {
    lenient.parseToJsonElement(text)
} catch (error: IllegalArgumentException) {
    throw JSONException(error.message ?: "invalid JSON", error)
}

private fun JsonElement.toValue(): Any = when (this) {
    is JsonObject -> JSONObject(this)
    is JsonArray -> JSONArray(this)
    is JsonNull -> JSONObject.NULL
    is JsonPrimitive -> when {
        isString -> content
        content == "true" -> true
        content == "false" -> false
        else -> content.toIntOrNull() ?: content.toLongOrNull() ?: content.toDoubleOrNull() ?: content
    }
}

private fun wrap(value: Any?): Any = when (value) {
    null -> JSONObject.NULL
    is String, is Number, is Boolean, is JSONObject, is JSONArray, JSONObject.NULL -> value
    is Map<*, *> -> JSONObject(value)
    is Collection<*> -> JSONArray(value)
    else -> value.toString()
}

private fun Any?.asNumber(): Number? = when (this) {
    is Number -> this
    is String -> toDoubleOrNull()
    else -> null
}

/** 长整数的字符串不能先转成小数，会丢掉末几位 */
private fun Any?.asLong(): Long? = (this as? String)?.toLongOrNull() ?: asNumber()?.toLong()

private fun Any?.asBoolean(): Boolean? = when (this) {
    is Boolean -> this
    is String -> if (equals("true", ignoreCase = true)) true else if (equals("false", ignoreCase = true)) false else null
    else -> null
}

private fun Any.toElement(): JsonElement = when (this) {
    JSONObject.NULL -> JsonNull
    is JSONObject -> JsonObject(values.mapValues { it.value.toElement() })
    is JSONArray -> JsonArray(values.map { it.toElement() })
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}
