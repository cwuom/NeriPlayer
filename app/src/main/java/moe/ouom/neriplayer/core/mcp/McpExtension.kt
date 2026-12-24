package moe.ouom.neriplayer.core.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** 局域网服务里听歌统计以外的那部分工具。没有打开时整个为空，客户端看不到它们 */
internal interface McpExtension {
    /** 连上以后客户端会先把这段交给模型 */
    val instructions: String
    val capabilities: List<String>
    val definitions: List<JsonElement>
    val maxRequestBytes: Int

    /** 工具名不认识时返回 null */
    suspend fun call(name: String, arguments: JsonObject): McpToolAnswer?

    /** 工具以外的请求，方法名不认识时返回 null */
    fun answer(method: String, params: JsonObject?): JsonObject?
}

internal class McpToolAnswer(val text: String, val structured: JsonObject?, val failed: Boolean, val jpeg: ByteArray? = null)

/** 参数写错了，和工具本身做不到是两回事，前者按协议报错 */
internal class McpArgumentException(message: String) : IllegalArgumentException(message)
