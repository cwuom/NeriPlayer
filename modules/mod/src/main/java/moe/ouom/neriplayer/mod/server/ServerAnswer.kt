package moe.ouom.neriplayer.mod.server

import java.io.IOException
import java.util.Base64
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 脚本对一个请求的回答，内容不可信。[stream] 不为空时连接留着，先发 [first]，再等着收模组推送的内容 */
internal class ServerAnswer(
    val status: Int, val type: String?, val headers: Map<String, String>, val body: ByteArray, val stream: String?, val first: String?
) {
    companion object {
        /** 二进制内容要先写成 base64 才能从脚本那边传过来，长出三分之一以后也要装得进一条消息 */
        private const val MAX_BYTES = 5 * 1024 * 1024
        private const val MAX_HEADERS = 32
        private val TYPES = mapOf(
            "html" to "text/html", "css" to "text/css", "js" to "text/javascript", "txt" to "text/plain", "md" to "text/plain", "csv" to "text/csv",
            "lrc" to "text/plain", "xml" to "text/xml", "json" to "application/json"
        ).mapValues { "${it.value}; charset=utf-8" } + mapOf(
            "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif",
            "avif" to "image/avif", "mp3" to "audio/mpeg", "ogg" to "audio/ogg", "opus" to "audio/ogg", "m4a" to "audio/mp4", "aac" to "audio/aac",
            "wav" to "audio/wav", "flac" to "audio/flac", "ttf" to "font/ttf", "otf" to "font/otf"
        )
        private const val MAX_HEADER_CHARS = 2_048
        private val NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}")
        private val VALUE = Regex("[\\x20-\\x7E]*")

        /** 连接、长度、跨域和 Cookie 都由应用负责。网址里有密钥，能告诉谁也由应用决定 */
        private val RESERVED = setOf(
            "connection", "keep-alive", "upgrade", "content-length", "transfer-encoding", "date", "set-cookie", "referrer-policy"
        )

        /** [open] 读模组自己包里的文件，没有这个文件时是空的 */
        fun read(value: JsonElement, open: (path: String) -> ByteArray? = { null }): ServerAnswer {
            val answer = value as? JsonObject ?: throw IOException("the handler returned no answer")
            val status = (answer["status"] as? JsonPrimitive)?.intOrNull ?: 200
            if (status !in 200..599) throw IOException("status must be from 200 to 599: $status")
            val headers = headers(answer["headers"] as? JsonObject)
            val type = headers.entries.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value ?: answer.text("type")
            if (type != null && !VALUE.matches(type)) throw IOException("the content type is not usable")
            answer.text("file")?.let { return ofFile(PackPaths.clean(it), status, type, headers, open) }
            val body = answer.text("body")?.toByteArray() ?: answer.text("bodyBase64")?.let(::decode) ?: ByteArray(0)
            if (body.size > MAX_BYTES) throw IOException("the answer is larger than ${MAX_BYTES / 1024 / 1024} MB")
            return ServerAnswer(
                status, type, headers.filterKeys { !it.equals("content-type", ignoreCase = true) }, body, answer.text("stream"), answer.text("first")
            )
        }

        /** 网页会来要各种文件，没有的照网站的规矩回答 404，不算模组出错 */
        private fun ofFile(path: String, status: Int, type: String?, headers: Map<String, String>, open: (String) -> ByteArray?): ServerAnswer {
            val body = open(path) ?: return ServerAnswer(404, "text/plain; charset=utf-8", emptyMap(), "there is no file '$path'".toByteArray(), null, null)
            val shown = type ?: TYPES[PackPaths.extension(path)] ?: "application/octet-stream"
            return ServerAnswer(status, shown, headers.filterKeys { !it.equals("content-type", ignoreCase = true) }, body, null, null)
        }

        private fun headers(given: JsonObject?): Map<String, String> {
            if (given == null) return emptyMap()
            if (given.size > MAX_HEADERS) throw IOException("more than $MAX_HEADERS headers")
            return given.entries.associate { (name, value) ->
                val text = (value as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (!NAME.matches(name) || !VALUE.matches(text) || text.length > MAX_HEADER_CHARS) throw IOException("the header $name is not usable")
                val lower = name.lowercase()
                if (lower in RESERVED || lower.startsWith("access-control-")) throw IOException("the header $name is set by the app")
                name to text
            }
        }

        private fun decode(text: String): ByteArray = try {
            Base64.getDecoder().decode(text)
        } catch (error: IllegalArgumentException) {
            throw IOException("the answer is not valid base64", error)
        }

        private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    }
}
