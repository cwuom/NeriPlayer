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

/** 对着的那个歌单。[platform] 为空的是用户的本地歌单，编号相同也和平台上的不是一回事 */
internal data class TracePlaylist(val id: String, val platform: String? = null)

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

    /** 说的是收藏下来的平台内容，不是本地歌单 */
    private val COLLECTIONS = setOf("library.save", "library.unsave", "library.isSaved", "library.savedSongs")
    private val SWITCHES = listOf("favorite", "liked", "saved", "enabled")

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

    /** 对着哪个歌单，没有时为空。来自哪里由操作的名字决定，给本地歌单的操作多写一个平台也不会被当成平台的 */
    fun playlist(name: String, value: JsonElement, id: String? = (value as? JsonObject)?.text("id")): TracePlaylist? {
        if (id == null) return null
        if (name.startsWith("platform.") || name in COLLECTIONS) return (value as? JsonObject)?.text("platform")?.let { TracePlaylist(id, it) }
        return if (name.startsWith("library.")) TracePlaylist(id) else null
    }

    /** 模组改歌单时只给编号，歌单叫什么要从它之前读到的列表里认 */
    fun titlesIn(name: String, value: JsonElement, answer: JsonElement): Map<TracePlaylist, String> =
        titlesById(name, value, answer).mapNotNull { (id, title) -> playlist(name, value, id)?.let { it to title } }.toMap()

    private fun titlesById(name: String, value: JsonElement, answer: JsonElement): Map<String, String> = when {
        name.endsWith(".playlists") -> (answer as? JsonArray).orEmpty().mapNotNull { playlist ->
            val fields = playlist as? JsonObject
            fields?.text("id")?.let { id -> fields.text("title")?.let { id to it } }
        }.toMap()
        name.endsWith(".create") -> {
            val id = (answer as? JsonPrimitive)?.contentOrNull
            val title = (value as? JsonObject)?.text("title")
            if (id == null || title == null) emptyMap() else mapOf(id to title)
        }
        name.endsWith(".rename") -> {
            val fields = value as? JsonObject
            // 应用可能把太长或重复的名字改过，以它回答的为准；平台不回答
            val title = (answer as? JsonPrimitive)?.contentOrNull?.take(MAX_CHARS) ?: fields?.text("title")
            fields?.text("id")?.let { id -> title?.let { mapOf(id to it) } }.orEmpty()
        }
        else -> emptyMap()
    }

    fun hostOf(url: String): String? = url.toHttpUrlOrNull()?.let(::hostOf)

    fun hostOf(url: HttpUrl): String = if (url.port == HttpUrl.defaultPort(url.scheme)) url.host else "${url.host}:${url.port}"

    private fun JsonObject.text(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf(String::isNotBlank)?.let { if (name == "url") it else it.take(MAX_CHARS) }
}
