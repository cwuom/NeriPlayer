package moe.ouom.neriplayer.mod.workshop

import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.pack.PackPaths

/** [structured] 为空时只有文字，例如源码。[jpeg] 是一起交回去的图片 */
class WorkshopAnswer(val text: String, val structured: JsonObject? = null, val failed: Boolean = false, val jpeg: ByteArray? = null)

/** 参数写错了，和工具本身做不到是两回事，前者按协议报错 */
class WorkshopArgumentException(message: String) : IllegalArgumentException(message)

/** 一个工具。说明和处理写在一起，免得两边对不上。[readOnly] 的不改任何东西 */
internal class WorkshopTool(
    val name: String,
    private val about: String,
    private val readOnly: Boolean,
    private val fields: List<Field> = emptyList(),
    private val replaces: Boolean = false,
    private val reachesNetwork: Boolean = false,
    val run: suspend (ModWorkshop, WorkshopInput) -> WorkshopAnswer
) {
    /** [type] 是 JSON Schema 的类型，为空时什么都可以 */
    class Field(
        val name: String, val type: String?, val about: String = "", val required: Boolean = false,
        val choices: List<String> = emptyList(), val items: List<Field> = emptyList()
    )

    /** `tools/list` 里的样子 */
    val definition: JsonObject = buildJsonObject {
        put("name", name)
        put("description", about)
        put("inputSchema", schema(fields))
        putJsonObject("annotations") {
            put("readOnlyHint", readOnly)
            if (!readOnly) put("destructiveHint", replaces)
            put("openWorldHint", reachesNetwork)
        }
    }

    /** 名字写错的参数如果悄悄忽略，对方会以为改成了，所以直接说清楚有哪些 */
    fun check(arguments: JsonObject) {
        val unknown = arguments.keys.firstOrNull { key -> fields.none { it.name == key } } ?: return
        val known = if (fields.isEmpty()) "none" else fields.joinToString(transform = Field::name)
        throw WorkshopArgumentException("$name has no argument \"$unknown\". Its arguments: $known")
    }

    private fun schema(fields: List<Field>): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { fields.forEach { field -> putJsonObject(field.name) { describe(field) } } }
        val required = fields.filter(Field::required).map { JsonPrimitive(it.name) }
        if (required.isNotEmpty()) put("required", JsonArray(required))
        put("additionalProperties", false)
    }

    private fun JsonObjectBuilder.describe(field: Field) {
        field.type?.let { put("type", it) }
        if (field.about.isNotEmpty()) put("description", field.about)
        if (field.choices.isNotEmpty()) put("enum", JsonArray(field.choices.map(::JsonPrimitive)))
        if (field.items.isNotEmpty()) put("items", schema(field.items))
    }
}

/** 调用工具时给的参数 */
internal class WorkshopInput(private val values: JsonObject) {
    fun text(key: String): String = optional(key) ?: throw WorkshopArgumentException("$key must be a string")

    fun optional(key: String): String? = (values[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

    fun number(key: String, fallback: Long = 0L): Long = (values[key] as? JsonPrimitive)?.longOrNull ?: fallback

    fun decimal(key: String, fallback: Float): Float = (values[key] as? JsonPrimitive)?.floatOrNull ?: fallback

    fun flag(key: String): Boolean = (values[key] as? JsonPrimitive)?.content == "true"

    fun value(key: String): JsonElement? = values[key]

    fun fields(key: String): JsonObject = values[key] as? JsonObject ?: JsonObject(emptyMap())

    /** 几处一起改时每一处的参数 */
    fun each(key: String): List<WorkshopInput> = (values[key] as? JsonArray).orEmpty().map {
        WorkshopInput(it as? JsonObject ?: throw WorkshopArgumentException("$key must be a list of objects"))
    }

    /** 交上来的一个脚本或者几个文件，都没有写时为空 */
    fun handedIn(): HandedIn? {
        val source = optional("source")
        val files = values["files"]
        if (source != null && files != null) throw WorkshopArgumentException("Pass files or source, not both")
        if (source != null) return HandedIn(optional("id"), mapOf(PackPaths.ENTRY to source.toByteArray()), single = true)
        if (files == null) return null
        val given = files as? JsonObject ?: throw WorkshopArgumentException("files must be an object with a path for each content")
        return HandedIn(optional("id"), given.entries.associate { (path, content) -> PackPaths.clean(path) to if (content is JsonNull) null else bytes(path, content) })
    }

    private fun bytes(path: String, content: JsonElement): ByteArray {
        if (PackPaths.isClutter(path)) throw WorkshopArgumentException("$path is only for editors on a computer, leave it out")
        if (content is JsonPrimitive && content.isString) return content.content.toByteArray()
        val encoded = ((content as? JsonObject)?.get("base64") as? JsonPrimitive)?.contentOrNull
            ?: throw WorkshopArgumentException("$path must be a text or {\"base64\": \"...\"}")
        try {
            return Base64.getMimeDecoder().decode(encoded.substringAfter("base64,"))
        } catch (_: IllegalArgumentException) {
            throw WorkshopArgumentException("$path is not valid base64")
        }
    }

    /** 这次操作的是哪个模组，只用来记给用户看 */
    fun mod(): String = optional("id") ?: (optional("source") ?: (fields("files")[PackPaths.ENTRY] as? JsonPrimitive)?.contentOrNull)?.let(HandedIn::idIn).orEmpty()
}
