@file:Suppress("PackageDirectoryMismatch")

package com.google.gson

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import kotlin.reflect.KClass

enum class Strictness { LENIENT, LEGACY_STRICT, STRICT }

class JsonSyntaxException(message: String) : RuntimeException(message)

/** 只支持读成 [JsonObject]；反射映射到数据类在苹果平台做不到 */
class Gson {
    fun fromJson(text: String, @Suppress("UNUSED_PARAMETER") type: KClass<JsonObject>): JsonObject? {
        val reader = JsonReader(InputStreamReader(ByteArrayInputStream(text.encodeToByteArray()), Charset.UTF_8))
        if (reader.peek() == JsonToken.END_DOCUMENT) return null
        val value = try {
            read(reader).also { if (reader.peek() != JsonToken.END_DOCUMENT) throw JsonSyntaxException("trailing content") }
        } catch (error: IllegalStateException) {
            throw JsonSyntaxException(error.message.orEmpty())
        }
        return if (value.isJsonNull) null else value.asJsonObject
    }

    private fun read(reader: JsonReader): JsonElement = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> JsonObject().also { target ->
            reader.beginObject()
            while (reader.hasNext()) target.add(reader.nextName(), read(reader))
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JsonArray().also { target ->
            reader.beginArray()
            while (reader.hasNext()) target.add(read(reader))
            reader.endArray()
        }
        JsonToken.STRING -> JsonPrimitive(reader.nextString(), isString = true)
        JsonToken.NUMBER -> JsonPrimitive(reader.nextString(), isString = false)
        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean().toString(), isString = false)
        JsonToken.NULL -> JsonNull.also { reader.nextNull() }
        else -> throw JsonSyntaxException("unexpected token")
    }
}

class GsonBuilder {
    fun setStrictness(@Suppress("UNUSED_PARAMETER") strictness: Strictness): GsonBuilder = this
    fun create(): Gson = Gson()
}

sealed class JsonElement {
    val isJsonObject: Boolean get() = this is JsonObject
    val isJsonArray: Boolean get() = this is JsonArray
    val isJsonPrimitive: Boolean get() = this is JsonPrimitive
    val isJsonNull: Boolean get() = this === JsonNull
    val asJsonObject: JsonObject get() = this as? JsonObject ?: throw IllegalStateException("Not a JSON Object")
    val asJsonArray: JsonArray get() = this as? JsonArray ?: throw IllegalStateException("Not a JSON Array")
    val asJsonPrimitive: JsonPrimitive get() = this as? JsonPrimitive ?: throw IllegalStateException("Not a JSON Primitive")
    open val asString: String get() = throw UnsupportedOperationException()
    val asBoolean: Boolean get() = asString == "true"
    val asInt: Int get() = asString.toInt()
    val asLong: Long get() = asString.toLong()
}

data object JsonNull : JsonElement()

class JsonPrimitive internal constructor(override val asString: String, val isString: Boolean) : JsonElement()

class JsonObject : JsonElement() {
    private val values = LinkedHashMap<String, JsonElement>()

    internal fun add(name: String, value: JsonElement) {
        if (values.put(name, value) != null) throw JsonSyntaxException("duplicate key: $name")
    }

    operator fun get(name: String): JsonElement? = values[name]
    fun has(name: String): Boolean = name in values
    fun getAsJsonObject(name: String): JsonObject? = values[name]?.asJsonObject
}

class JsonArray : JsonElement(), Iterable<JsonElement> {
    private val values = ArrayList<JsonElement>()

    internal fun add(value: JsonElement) { values += value }
    fun size(): Int = values.size
    operator fun get(index: Int): JsonElement = values[index]
    override fun iterator(): Iterator<JsonElement> = values.iterator()
}
