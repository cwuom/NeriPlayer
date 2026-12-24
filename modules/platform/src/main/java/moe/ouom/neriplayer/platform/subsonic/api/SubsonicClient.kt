package moe.ouom.neriplayer.platform.subsonic.api

import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Subsonic JSON transport. Server error messages and authenticated URLs are never exposed. */
class SubsonicClient(private val client: OkHttpClient) {
    suspend fun call(profile: SubsonicProfile, password: String, method: String,
                     parameters: Map<String, String> = emptyMap()): JSONObject {
        val request = Request.Builder().url(requestUrl(profile, password, method, parameters)).build()
        return try { client.newCall(request).awaitResponse { response ->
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

    companion object {
        private const val TAG = "NERI-Subsonic"
        internal const val RESPONSE_BYTES = 4L * 1024 * 1024
        // 歌单和收藏没有分页参数，每首歌约 1 KB，几千首就会超过普通上限
        internal const val UNPAGED_RESPONSE_BYTES = 16L * 1024 * 1024
        private val UNPAGED_SONG_METHODS = setOf("getPlaylist", "getStarred2")
        private val random = SecureRandom()
        fun requestUrl(profile: SubsonicProfile, password: String, method: String,
                       parameters: Map<String, String> = emptyMap()): HttpUrl {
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
                .apply { parameters.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }

    }
}
