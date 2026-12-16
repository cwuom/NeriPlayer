package moe.ouom.neriplayer.platform.subsonic.api

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import okhttp3.Interceptor
import okhttp3.Response
import org.json.JSONObject

private const val TAG = "NERI-SubsonicResource"

/** Resolve credential-free media references for the existing Media3 and Coil HTTP clients. */
class SubsonicResourceInterceptor(private val accounts: () -> SubsonicAccounts) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val markedCover = request.url.fragment?.startsWith("neri-cover") == true
        if (request.url.host != ServerSongRef.RESOURCE_HOST && !markedCover) return chain.proceed(request)
        try {
            val store = accounts()
            val cover = if (markedCover) requireNotNull(SubsonicCoverReference.parse(request.url)) else null
            val path = request.url.pathSegments
            val ref = if (cover == null) {
                require(path.size == 4 && path[0] == "v1")
                ServerSongRef.reference(path[1], path[3])
            } else null
            val credentials = try {
                if (cover != null) store.coverCredentials(cover) else store.credentials(requireNotNull(ref).profileId)
            } catch (error: IllegalStateException) {
                NPLogger.fallback(TAG, "资源所属账号不可用: cover=$markedCover, profile=${ref?.profileId}", error)
                throw SubsonicException.accountUnavailable()
            }
            val parameters = mutableMapOf("id" to (cover?.coverArtId ?: requireNotNull(ref).songId))
            val method = if (cover != null) {
                parameters["size"] = "600"
                "getCoverArt"
            } else when (path[2]) {
                "stream", "download" -> { parameters["format"] = "raw"; path[2] }
                "cover" -> { parameters["size"] = "600"; "getCoverArt" }
                else -> throw IOException("无效的服务器资源类型")
            }
            val url = SubsonicClient.requestUrl(credentials.profile, credentials.password, method, parameters)
            val response = chain.proceed(request.newBuilder().url(url)
                .removeHeader("Authorization").removeHeader("Cookie")
                .removeHeader("Referer").removeHeader("Origin").build())
            // media callers need Content-Range to distinguish an EOF probe from an invalid offset
            // keep the opaque request even on errors so transport credentials cannot escape
            if ((method == "stream" || method == "download") && response.code == 416) {
                return response.newBuilder().request(request).build()
            }
            val type = response.header("Content-Type").orEmpty()
            if (!response.isSuccessful) {
                val error = SubsonicException.http(response.code, response.header("Retry-After"))
                response.close()
                throw error
            }
            if (type.contains("xml", true) || type.contains("json", true) || type.contains("html", true)) {
                response.use {
                    val text = it.peekBody(65_536L).string()
                    val code = if (type.contains("json", true)) {
                        runCatching { JSONObject(text).optJSONObject("subsonic-response")
                            ?.optJSONObject("error")?.getInt("code") }.getOrNull()
                    } else if (type.contains("xml", true)) {
                        Regex("<error\\b[^>]*\\bcode\\s*=\\s*[\"']([0-9]+)[\"']")
                            .find(text)?.groupValues?.get(1)?.toIntOrNull()
                    } else null
                    NPLogger.w(TAG, "资源请求没有返回媒体: method=$method, contentType=$type, code=$code, id=${parameters["id"]}")
                    throw code?.let { value -> SubsonicException.protocol(value) }
                        ?: SubsonicException(-1, "音乐服务器未返回有效媒体")
                }
            }
            // Callers and caches keep the opaque URL; credentials stay inside the transport.
            return response.newBuilder().request(request).build()
        } catch (error: IOException) {
            throw SubsonicException.transport(error)
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "资源引用或配置无效: cover=$markedCover", error)
            throw SubsonicException(-1, "音乐服务器资源引用或配置无效")
        }
    }
}
