package moe.ouom.neriplayer.platform.subsonic.api

import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/** Subsonic JSON transport. Server error messages and authenticated URLs are never exposed. */
class SubsonicClient(private val client: OkHttpClient) {
    // 重放一次会多加几首或按旧行号再删一首；不用空闲连接，就不会因为服务器早已断开它而失败
    private val writer by lazy {
        client.newBuilder().retryOnConnectionFailure(false).connectionPool(ConnectionPool(0, 1L, TimeUnit.SECONDS))
            .addNetworkInterceptor { chain -> chain.proceed(chain.request()).withoutImmediateRetry() }.build()
    }

    /** [lists] 里的参数按同名重复传，例如一次收藏多首歌的 `id` */
    suspend fun call(profile: SubsonicProfile, password: String, method: String,
                     parameters: Map<String, String> = emptyMap(),
                     lists: Map<String, List<String>> = emptyMap()): JSONObject {
        val request = Request.Builder().url(requestUrl(profile, password, method, parameters, lists)).build()
        val sender = if (method in UNREPEATABLE_METHODS) writer else client
        return try { sender.newCall(request).awaitResponse { response ->
            if (!response.isSuccessful) throw SubsonicException.http(response.code, response.header("Retry-After"))
            val body = response.body
            val source = body.source()
            val limit = if (method in UNPAGED_SONG_METHODS) UNPAGED_RESPONSE_BYTES else RESPONSE_BYTES
            if (source.request(limit + 1)) {
                NPLogger.w(TAG, "响应超过上限: method=$method, limit=$limit, contentLength=${body.contentLength()}")
                throw SubsonicException(-1, "服务器响应过大")
            }
            val root = try { JSONObject(source.readUtf8()).getJSONObject("subsonic-response") }
            catch (error: org.json.JSONException) {
                // 异常消息会带上响应正文，只记类型
                NPLogger.w(TAG, "响应不是 Subsonic JSON: method=$method, status=${response.code}, " +
                    "contentType=${response.header("Content-Type")}, error=${error.javaClass.simpleName}")
                throw SubsonicException(-1, "服务器响应格式不正确")
            }
            if (root.optString("status") != "ok") {
                val code = root.optJSONObject("error")?.optInt("code", -1) ?: -1
                val failure = SubsonicException.protocol(code)
                NPLogger.w(TAG, "服务器拒绝请求: method=$method, code=$code, kind=${failure.kind}, " +
                    "server=${root.optString("type")} ${root.optString("serverVersion")}, api=${root.optString("version")}")
                throw failure
            }
            root
        } } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SubsonicException) {
            throw error
        } catch (error: IOException) {
            throw SubsonicException.transport(error)
        }
    }

    /** 读取第三方地址上的一小段文本，不带任何账号信息；太大说明不是播放列表，返回 null。一起给出跳转之后的地址 */
    internal suspend fun smallText(url: HttpUrl): Pair<HttpUrl, String>? = try {
        client.newCall(Request.Builder().url(url).build()).awaitResponse { response ->
            if (!response.isSuccessful) throw SubsonicException.http(response.code, response.header("Retry-After"))
            val source = response.body.source()
            if (source.request(SMALL_TEXT_BYTES + 1)) null else response.request.url to source.readUtf8()
        }
    } catch (error: IOException) {
        throw SubsonicException.transport(error)
    }

    companion object {
        private const val TAG = "NERI-Subsonic"
        private const val SMALL_TEXT_BYTES = 64L * 1024
        internal const val RESPONSE_BYTES = 4L * 1024 * 1024
        // 歌单和收藏没有分页参数，每首歌约 1 KB，几千首就会超过普通上限
        internal const val UNPAGED_RESPONSE_BYTES = 16L * 1024 * 1024
        private val UNPAGED_SONG_METHODS = setOf("getPlaylist", "getStarred2", "getPlayQueue", "createShare")
        private val UNREPEATABLE_METHODS = setOf("createPlaylist", "updatePlaylist", "createShare")
        private val random = SecureRandom()
        fun requestUrl(profile: SubsonicProfile, password: String, method: String,
                       parameters: Map<String, String> = emptyMap(),
                       lists: Map<String, List<String>> = emptyMap()): HttpUrl {
            require(method.matches(Regex("[A-Za-z][A-Za-z0-9]*"))) {
                "Invalid Subsonic method name"
            }
            val salt = ByteArray(16).also(random::nextBytes).toHex()
            val token = MessageDigest.getInstance("MD5")
                .digest((password + salt).toByteArray(Charsets.UTF_8)).toHex()
            return profile.baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("rest").addPathSegment("$method.view")
                .addQueryParameter("u", profile.username).addQueryParameter("t", token)
                .addQueryParameter("s", salt).addQueryParameter("v", "1.16.1")
                .addQueryParameter("c", "NeriPlayer").addQueryParameter("f", "json")
                .apply {
                    parameters.forEach { (key, value) -> addQueryParameter(key, value) }
                    lists.forEach { (key, values) -> values.forEach { addQueryParameter(key, it) } }
                }.build()
        }

        /** OkHttp 收到 503 加 `Retry-After: 0` 会立刻自己重发，和 retryOnConnectionFailure 无关 */
        private fun Response.withoutImmediateRetry(): Response =
            if (code == 503 && header("Retry-After")?.toIntOrNull() == 0) newBuilder().removeHeader("Retry-After").build() else this

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }

    }
}
