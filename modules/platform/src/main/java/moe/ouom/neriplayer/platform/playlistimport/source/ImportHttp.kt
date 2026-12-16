package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val IMPORT_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/126.0.0.0 Safari/537.36"
internal const val IMPORT_MOBILE_USER_AGENT =
    "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
        "Version/16.0 Mobile/15E148 Safari/604.1"

/** 歌单接口返回的 JSON 再大也到不了这个量级，超出的部分直接丢弃 */
private const val MAX_IMPORT_BODY_BYTES = 8L * 1024 * 1024
private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

internal class ImportHttpPage(val finalUrl: String, val body: String)

/** 导入歌单用到的几个外部接口都很简单，这里只做请求、限长和状态码检查 */
internal class ImportHttp(private val client: OkHttpClient) {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        return fetch(url, headers).body
    }

    /** 跟随跳转，返回最终落地的地址和页面内容 */
    suspend fun fetch(url: String, headers: Map<String, String> = emptyMap()): ImportHttpPage {
        return execute(newRequest(url, headers).build())
    }

    suspend fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): String {
        return execute(newRequest(url, headers).post(json.toRequestBody(jsonMediaType)).build()).body
    }

    private fun newRequest(url: String, headers: Map<String, String>): Request.Builder {
        val builder = Request.Builder().url(url)
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", IMPORT_DESKTOP_USER_AGENT)
        }
        headers.forEach { (name, value) -> builder.header(name, value) }
        return builder
    }

    private suspend fun execute(request: Request): ImportHttpPage {
        return client.newCall(request).awaitResponse { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} ${request.url.host}")
            ImportHttpPage(
                finalUrl = response.request.url.toString(),
                body = response.peekBody(MAX_IMPORT_BODY_BYTES).string()
            )
        }
    }
}
