package moe.ouom.neriplayer.mod.trace

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 从交接的内容里认出“对着什么做的”
 *
 * 只看下面写明的几样：网址里的主机、歌名、歌单名、平台、几首歌和开关。搜索的文字、表单、请求头、存下的数据、
 * 弹窗和歌词都不看，以后新增的参数没有写在这里也不会被记下
 */
internal object TraceSubject {
    private const val MAX_CHARS = 60

    /** 一秒钟可能有好几次的，不分是哪首歌，全部合并在一起 */
    private val STREAMS = setOf(ModHook.LyricLine.id, ModHook.LyricWord.id, "audio.frame")
    private val SWITCHES = listOf("favorite", "liked", "enabled")

    fun read(kind: TraceKind, name: String, value: JsonElement, permission: ModPermission?): TraceEntry {
        val fields = value as? JsonObject
        if (fields == null || name in STREAMS) return TraceEntry(kind, name, permission = permission?.id)
        return TraceEntry(
            kind, name,
            permission = permission?.id,
            subject = fields.text("url")?.let(::hostOf) ?: titleIn(name, fields),
            place = fields.text("platform"),
            items = ((fields["songs"] ?: fields["items"]) as? JsonArray)?.size ?: 0,
            on = SWITCHES.firstNotNullOfOrNull { (fields[it] as? JsonPrimitive)?.booleanOrNull }
        )
    }

    /** 歌单名只在新建、改名和打开歌单时才有，其他地方的 `title` 可能是用户填的内容 */
    private fun titleIn(name: String, fields: JsonObject): String? = when {
        name.endsWith(".create") || name.endsWith(".rename") || name == ModHook.LoadPlaylist.id -> fields.text("title")
        else -> (fields["song"] as? JsonObject)?.text("title")
    }

    /** 对着哪个歌单，没有时为空 */
    fun playlistId(name: String, value: JsonElement): String? =
        if (name.startsWith("library.") || name.startsWith("platform.")) (value as? JsonObject)?.text("id") else null

    /** 模组改歌单时只给编号，歌单叫什么要从它之前读到的列表里认 */
    fun titlesIn(name: String, value: JsonElement, answer: JsonElement): Map<String, String> = when {
        name.endsWith(".playlists") -> (answer as? JsonArray).orEmpty().mapNotNull { playlist ->
            val fields = playlist as? JsonObject
            fields?.text("id")?.let { id -> fields.text("title")?.let { id to it } }
        }.toMap()
        name.endsWith(".create") -> {
            val id = (answer as? JsonPrimitive)?.contentOrNull
            val title = (value as? JsonObject)?.text("title")
            if (id == null || title == null) emptyMap() else mapOf(id to title)
        }
        else -> emptyMap()
    }

    fun hostOf(url: String): String? = url.toHttpUrlOrNull()?.let(::hostOf)

    fun hostOf(url: HttpUrl): String = if (url.port == HttpUrl.defaultPort(url.scheme)) url.host else "${url.host}:${url.port}"

    private fun JsonObject.text(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf(String::isNotBlank)?.let { if (name == "url") it else it.take(MAX_CHARS) }
}
