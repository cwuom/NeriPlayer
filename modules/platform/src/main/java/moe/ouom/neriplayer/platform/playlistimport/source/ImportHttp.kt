package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.playlistimport.link.isPlaylistImportLinkHost
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

/** 短链一般跳一两次就到落地页，再多就是出了问题 */
private const val MAX_IMPORT_REDIRECTS = 5

internal class ImportHttpPage(val finalUrl: String, val body: String)

/** 一次请求的结果：拿到了页面，或者被要求跳到 [redirect] */
private class ImportHttpStep(val page: ImportHttpPage? = null, val redirect: HttpUrl? = null)

/**
 * 导入歌单用到的几个外部接口都很简单，这里只做请求、限长和状态码检查。
 *
 * 请求只发往几个音乐平台自己的域名。跳转不交给 OkHttp 自动跟，而是一跳一跳地自己发，
 * 每一跳发出去之前都先检查域名：短链指到哪里由对方说了算，不能让它把请求带到别的站点。
 */
internal class ImportHttp(client: OkHttpClient) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        return fetch(url, headers).body
    }

    /** 跟随跳转，返回最终落地的地址和页面内容 */
    suspend fun fetch(url: String, headers: Map<String, String> = emptyMap()): ImportHttpPage {
        var target = url.toHttpUrlOrNull() ?: throw IOException("bad url")
        repeat(MAX_IMPORT_REDIRECTS + 1) {
            val step = execute(newRequest(target, headers).build())
            step.page?.let { return it }
            target = step.redirect ?: throw IOException("redirect without location")
        }
        throw IOException("too many redirects")
    }

    suspend fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): String {
        val target = url.toHttpUrlOrNull() ?: throw IOException("bad url")
        val step = execute(newRequest(target, headers).post(json.toRequestBody(jsonMediaType)).build())
        return step.page?.body ?: throw IOException("unexpected redirect ${target.host}")
    }

    private fun newRequest(url: HttpUrl, headers: Map<String, String>): Request.Builder {
        val builder = Request.Builder().url(url)
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", IMPORT_DESKTOP_USER_AGENT)
        }
        headers.forEach { (name, value) -> builder.header(name, value) }
        return builder
    }

    private suspend fun execute(request: Request): ImportHttpStep {
        val host = request.url.host
        if (!isPlaylistImportLinkHost(host)) throw IOException("blocked host $host")
        return client.newCall(request).awaitResponse { response ->
            when {
                response.isRedirect -> ImportHttpStep(
                    redirect = response.header("Location")?.let(request.url::resolve)
                        ?: throw IOException("redirect without location")
                )
                !response.isSuccessful -> throw IOException("HTTP ${response.code} $host")
                else -> ImportHttpStep(
                    page = ImportHttpPage(
                        finalUrl = request.url.toString(),
                        body = response.peekBody(MAX_IMPORT_BODY_BYTES).string()
                    )
                )
            }
        }
    }
}
