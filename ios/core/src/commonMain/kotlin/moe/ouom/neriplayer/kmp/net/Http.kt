package moe.ouom.neriplayer.kmp.net

internal class HttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val timeoutSeconds: Int = 15
)

internal class HttpResponse(
    val status: Int,
    /** 名称统一小写 */
    val headers: Map<String, String>,
    /** 本次响应下发的 Cookie，已经过期的不在里面 */
    val cookies: Map<String, String>,
    val body: ByteArray,
    /** 跟着跳转之后最终的地址 */
    val finalUrl: String = ""
) {
    val isSuccessful: Boolean get() = status in 200..299
    fun text(): String = body.decodeToString()
}

internal interface HttpTransport {
    /** 网络失败抛 [NeriException]，协程取消时要真正中断请求 */
    suspend fun execute(request: HttpRequest): HttpResponse
}

internal expect fun createPlatformHttpTransport(): HttpTransport

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
private const val HEX_UPPER = "0123456789ABCDEF"

/** RFC 3986 百分号编码，空格写成 %20；B 站签名和表单都用这一种 */
internal fun percentEncode(text: String): String = buildString(text.length + 16) {
    for (byte in text.encodeToByteArray()) {
        val value = byte.toInt() and 0xff
        val char = value.toChar()
        if (value < 0x80 && char in UNRESERVED) {
            append(char)
        } else {
            append('%').append(HEX_UPPER[value ushr 4]).append(HEX_UPPER[value and 0x0f])
        }
    }
}

internal fun encodeQuery(params: Map<String, String>): String =
    params.entries.joinToString("&") { (key, value) -> "${percentEncode(key)}=${percentEncode(value)}" }

internal fun appendQuery(url: String, params: Map<String, String>): String {
    if (params.isEmpty()) return url
    val separator = if ('?' in url) '&' else '?'
    return "$url$separator${encodeQuery(params)}"
}

internal fun cookieHeader(cookies: Map<String, String>): String? =
    cookies.entries.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        .joinToString("; ") { "${it.key}=${it.value}" }
        .takeIf { it.isNotEmpty() }

/** 已知平台的图片和音频都支持 HTTPS，接口却常给 http 地址，统一升级避免明文传输 */
internal fun httpsUrl(raw: String?): String? {
    val url = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("http://") -> "https://" + url.removePrefix("http://")
        else -> url
    }
}
