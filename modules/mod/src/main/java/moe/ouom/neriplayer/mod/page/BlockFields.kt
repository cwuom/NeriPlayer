package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import moe.ouom.neriplayer.mod.manifest.ModIcon
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 脚本写的几项内容
 *
 * 没写的保持原来的样子，写成 null 或者写错了类型的回到默认值，所以新建和只改几项读的是同一套规则
 */
internal class BlockFields(private val values: JsonObject) {
    operator fun get(name: String): JsonElement? = values[name]

    fun has(name: String): Boolean = name in values

    fun <T> read(name: String, old: T, empty: T, read: (JsonElement) -> T?): T {
        val value = values[name] ?: return old
        return read(value) ?: empty
    }

    fun text(name: String, old: String, limit: Int = SHORT_CHARS): String =
        read(name, old, "") { (it as? JsonPrimitive)?.contentOrNull?.take(limit) }

    /** 分得清空的文字和没写的那种 */
    fun words(name: String, old: String?): String? = read(name, old, null) { (it as? JsonPrimitive)?.contentOrNull?.take(LONG_CHARS) }

    fun flag(name: String, old: Boolean, empty: Boolean = false): Boolean =
        read(name, old, empty) { (it as? JsonPrimitive)?.booleanOrNull }

    fun number(name: String, old: Float, empty: Float = 0f): Float = read(name, old, empty, ::finite)

    /** 控件的值，写成 null 就是没有写 */
    fun switched(name: String, old: Boolean?): Boolean? = read(name, old, null) { (it as? JsonPrimitive)?.booleanOrNull }

    fun position(name: String, old: Float?): Float? = read(name, old, null, ::finite)

    /** 从 0 到 1，没有时是空 */
    fun portion(name: String, old: Float?): Float? = read(name, old, null) { finite(it)?.coerceIn(0f, 1f) }

    fun count(name: String): Int? = (values[name] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }

    fun primitive(name: String, old: JsonPrimitive?): JsonPrimitive? =
        read(name, old, null) { value -> (value as? JsonPrimitive)?.takeIf { it.contentOrNull != null && it.content.length <= SHORT_CHARS } }

    fun <E : Enum<E>> choice(name: String, old: E, choices: List<E>): E = read(name, old, choices.first()) { value ->
        choices.firstOrNull { it.name.equals((value as? JsonPrimitive)?.contentOrNull, ignoreCase = true) }
    }

    /** 几个写在一起的短文字，例如一行里的几项说明 */
    fun texts(name: String, old: List<String>, limit: Int): List<String> = read(name, old, emptyList()) { value ->
        (value as? JsonArray)?.asSequence()?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.take(SHORT_CHARS) }
            ?.filter(String::isNotEmpty)?.take(limit)?.toList()
    }

    /** 网页地址，只认 http 和 https */
    fun web(name: String): String? = (values[name] as? JsonPrimitive)?.contentOrNull?.takeIf(::isWebAddress)

    /** 脚本里的函数，这里只有编号 */
    fun handler(name: String, old: Long?): Long? = read(name, old, null, ::handlerOf)

    fun icon(name: String, old: ModIcon?): ModIcon? = read(name, old, null) { value ->
        if (value !is JsonObject) null else try {
            json.decodeFromJsonElement<ModIcon>(value).takeIf { it.layers.size <= ModIcon.MAX_LAYERS }
        } catch (_: SerializationException) {
            null
        }
    }

    fun items(name: String): List<BlockFields>? = list(name)?.map(::BlockFields)

    fun list(name: String): List<JsonObject>? = values[name]?.let { objects(it) }

    companion object {
        const val SHORT_CHARS = 512
        const val LONG_CHARS = 10_000
        const val MAX_ITEMS = 1_000
        private const val MAX_URL_CHARS = 2_048
        private const val HANDLER = "@"
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

        fun handler(number: Long): JsonObject = JsonObject(mapOf(HANDLER to JsonPrimitive(number)))

        fun handlerOf(value: JsonElement): Long? = ((value as? JsonObject)?.get(HANDLER) as? JsonPrimitive)?.longOrNull

        /** 列表里可以只写文字，等于只有标题 */
        fun objects(value: JsonElement): List<JsonObject> = (value as? JsonArray).orEmpty().asSequence().take(MAX_ITEMS).mapNotNull {
            when (it) {
                is JsonObject -> it
                is JsonPrimitive -> JsonObject(mapOf("title" to it)).takeIf { _ -> it.contentOrNull != null }
                else -> null
            }
        }.toList()

        fun isWebAddress(text: String): Boolean = text.length <= MAX_URL_CHARS && text.toHttpUrlOrNull() != null

        fun finite(value: JsonElement?): Float? = (value as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite)
    }
}
