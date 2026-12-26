package moe.ouom.neriplayer.ui.bigscreen.phone

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.network.server.BoundedHttpServer

/** 网页上的一个输入框 */
internal class PhoneEntryField(val key: String, val label: String, val hint: String, val secret: Boolean, val required: Boolean)

/** 能选的文件。太大或是空的，网页当场就说，不用传完才知道 */
internal class PhoneEntryFile(val label: String, val tooLarge: String, val empty: String)

/** 网页要收些什么；[file] 不为空时还能选一个文件 */
internal class PhoneEntryForm(val fields: List<PhoneEntryField>, val file: PhoneEntryFile? = null)

/** 手机发来的内容。没选文件时 [file] 为空 */
internal class PhoneEntry(val values: Map<String, String>, val file: ByteArray?)

/** 网页上的字，跟着电视的语言走 */
internal class PhoneEntryText(val language: String, val title: String, val send: String, val sent: String, val failed: String)

/**
 * 让手机替电视填表的小网页
 *
 * 只在电视显示二维码时开着，收到一份能解开的内容就交给 [onEntered]。
 * 网页本身谁都能打开，里面没有任何已经填过的内容；没有二维码里的密钥，发过来的东西一概不认
 */
internal class PhoneEntryServer(
    template: String,
    text: PhoneEntryText,
    private val form: PhoneEntryForm,
    private val isLan: (InetAddress) -> Boolean,
    private val onEntered: (PhoneEntry) -> Unit
) : BoundedHttpServer(ANY, FREE_PORT, MAX_CONNECTIONS, if (form.file == null) DEADLINE_MILLIS else FILE_DEADLINE_MILLIS, "tv-phone-entry") {
    private val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
    private val page = template.replace(PLACE, pageData(text, form)).toByteArray()

    fun address(host: String): String = "http://$host:$listeningPort/#${key.toHex()}"

    override fun accepts(socket: Socket): Boolean = socket.localAddress.let { it.isLoopbackAddress || isLan(it) }

    override fun useGzipWhenAccepted(response: Response): Boolean = false

    override fun serve(session: IHTTPSession): Response = when {
        session.uri != "/" -> answer(Response.Status.NOT_FOUND)
        session.method == Method.GET -> show()
        session.method == Method.POST -> enter(session)
        else -> answer(Response.Status.METHOD_NOT_ALLOWED)
    }

    private fun show(): Response = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", ByteArrayInputStream(page), page.size.toLong()).apply {
        addHeader("Cache-Control", "no-store")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader("X-Frame-Options", "DENY")
        addHeader("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'")
    }

    private fun enter(session: IHTTPSession): Response {
        val size = session.headers["content-length"]?.toIntOrNull() ?: return answer(Response.Status.LENGTH_REQUIRED)
        if (size !in 1..(if (form.file == null) MAX_BODY_BYTES else MAX_BODY_BYTES + MAX_FILE_BYTES)) return answer(Response.Status.PAYLOAD_TOO_LARGE)
        val body = ByteArray(size).also { DataInputStream(session.inputStream).readFully(it) }
        val entry = PhoneEntryCipher.open(body, key)?.let(::read) ?: return answer(Response.Status.FORBIDDEN)
        return Entered { onEntered(entry) }
    }

    /** 前 4 个字节是文字部分有多长，后面剩下的是文件 */
    private fun read(message: ByteArray): PhoneEntry? = try {
        val length = if (message.size < Int.SIZE_BYTES) -1 else ByteBuffer.wrap(message).int
        if (length !in 0..message.size - Int.SIZE_BYTES) null else {
            val end = Int.SIZE_BYTES + length
            val sent = Json.parseToJsonElement(message.decodeToString(Int.SIZE_BYTES, end)).jsonObject
            PhoneEntry(
                values = form.fields.associate { it.key to sent[it.key]?.jsonPrimitive?.contentOrNull.orEmpty() },
                file = if (form.file == null || end == message.size) null else message.copyOfRange(end, message.size)
            )
        }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 拒绝时内容可能还没读完，不断开的话，剩下的会被当成下一次请求 */
    private fun answer(status: Response.Status): Response = newFixedLengthResponse(status, "text/plain", "").apply { closeConnection(true) }

    /** 先让手机收到“好了”，再告诉电视，不然电视那边一收到就关掉网页，手机会以为没发成功 */
    private class Entered(private val then: () -> Unit) : Response(Status.OK, "text/plain", ByteArrayInputStream(ByteArray(0)), 0) {
        override fun send(outputStream: OutputStream) {
            super.send(outputStream)
            then()
        }
    }

    private companion object {
        const val ANY = "0.0.0.0"
        const val FREE_PORT = 0
        const val KEY_BYTES = 16
        const val MAX_CONNECTIONS = 4
        const val DEADLINE_MILLIS = 15_000L
        const val MAX_BODY_BYTES = 64 * 1024

        /** 手机慢慢传一个几兆的文件要久一点 */
        const val FILE_DEADLINE_MILLIS = 90_000L
        const val PLACE = "/*PAGE*/null"
    }
}

/** 从手机发的文件最大多少，文字另算。网页要自己加密，再大手机就慢得像卡住了 */
internal const val MAX_FILE_BYTES = 8 * 1024 * 1024

/** 写进脚本里的数据，尖括号要转义，不能提前结束脚本标签 */
internal fun pageData(text: PhoneEntryText, form: PhoneEntryForm): String {
    val data: JsonObject = buildJsonObject {
        put("language", text.language)
        put("title", text.title)
        put("send", text.send)
        put("sent", text.sent)
        put("failed", text.failed)
        form.file?.let {
            putJsonObject("file") {
                put("label", it.label)
                put("max", MAX_FILE_BYTES)
                put("tooLarge", it.tooLarge)
                put("empty", it.empty)
            }
        }
        putJsonArray("fields") {
            form.fields.forEach { field ->
                addJsonObject {
                    put("key", field.key)
                    put("label", field.label)
                    put("hint", field.hint)
                    put("secret", field.secret)
                    put("required", field.required)
                }
            }
        }
    }
    return data.toString().replace("<", "\\u003c")
}
