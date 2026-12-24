package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.LocalAddress
import moe.ouom.neriplayer.mod.broker.LocalConnections
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.NetworkScope
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.PackedPictures
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * 应用替模组去取的歌曲文件和封面
 *
 * 取的人是应用，范围仍然是这个模组的：装在应用共用的客户端上，先认出模组给的地址、补上它要的请求头，
 * 连上以后再由 [connections] 核对真正到了哪里，重定向的每一跳都算。应用自己的登录信息不会跟着这些请求出去。
 * 没有模组给过地址时只多一次 volatile 读和一次判空
 */
class ModMedia(tunnelled: () -> Boolean = { false }) : Interceptor {
    /** [listed] 是播放列表里列出的分片、密钥和子列表。它们的地址来自服务器，模组没有报过，第一跳就要核对主机 */
    private class Origin(val modId: String, val headers: Map<String, String> = emptyMap(), val listed: Boolean = false)
    private class Passage(val origin: Origin, val url: HttpUrl)

    private val local = LocalConnections(tunnelled)
    private val known = object : LinkedHashMap<String, Origin>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Origin>) = size > MAX_URLS
    }

    @Volatile
    private var used = false

    @Volatile
    private var manager: ModManager? = null

    internal fun bind(manager: ModManager) {
        this.manager = manager
    }

    /** 同一个地址以最后一次为准，别的模组留下的请求头不会混进来 */
    internal fun remember(urls: List<String>, modId: String, declared: JsonObject?) {
        val origin = Origin(modId, declared?.let(::usableHeaders).orEmpty())
        synchronized(known) { urls.forEach { url -> url.toHttpUrlOrNull()?.let { known[it.toString()] = origin } } }
        used = true
    }

    private fun usableHeaders(declared: JsonObject): Map<String, String> = declared.mapNotNull { (name, value) ->
        val text = (value as? JsonPrimitive)?.takeIf { it != JsonNull }?.contentOrNull
        if (text == null || name.lowercase() in MANAGED || !isValid(name, text)) null else name to text
    }.toMap()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (PackedPictures.isAddress(request.url)) return PackedPictures.answer(request, manager ?: throw IOException("mods are not ready"))
        val origin = originOf(request.url) ?: return chain.proceed(request)
        val builder = request.newBuilder().tag(Passage::class.java, Passage(origin, request.url))
        origin.headers.forEach { (name, value) -> builder.header(name, value) }
        val traces = manager?.traces ?: return chain.proceed(builder.build())
        return traces.media(origin.modId, request.url) { chain.proceed(builder.build()) }
    }

    private fun originOf(url: HttpUrl): Origin? =
        (if (used) synchronized(known) { known[url.toString()] } else null)
            ?: owner(url.fragment, OWNER_MARK)?.let { Origin(it) }
            ?: owner(url.fragment, PLAYLIST_MARK)?.let { Origin(it, listed = true) }

    /** 装成网络拦截器，跳转之后的每一次连接都会经过这里 */
    val connections = Interceptor { chain ->
        val request = chain.request()
        val passage = request.tag(Passage::class.java) ?: return@Interceptor chain.proceed(request)
        val moved = passage.origin.listed || request.url.host != passage.url.host || request.url.port != passage.url.port
        val home = LocalAddress.isLocalLiteral(request.url.host) || local.isLocal(checkNotNull(chain.connection()))
        if (moved || home) requireAllowed(passage.origin.modId, request.url, moved, home)
        if (moved) manager?.traces?.moved(passage.origin.modId, request.url)
        chain.proceed(withoutAppCredentials(request, passage.origin.headers.keys, moved))
    }

    private fun requireAllowed(modId: String, url: HttpUrl, moved: Boolean, home: Boolean) {
        val manager = manager ?: throw ModDeniedException(ModPermission.LocalNetwork, "mods are not ready")
        // 冷启动时封面可能比模组索引先到，等一下比误拦好；走到这里的请求本来就很少
        runBlocking { withTimeoutOrNull(LOAD_WAIT_MILLIS) { manager.awaitLoaded() } }
        val scope = manager.find(modId)?.let(NetworkScope::of)
        try {
            if (home && scope?.localAllowed != true) {
                throw ModDeniedException(ModPermission.LocalNetwork, "${url.host} is on this device or the local network")
            }
            // 模组已经卸载时，存下来的封面仍然可以从公网取
            if (moved) scope?.requireAllowed(url)
        } catch (denied: ModDeniedException) {
            manager.logs.append(modId, 'w', "media was not loaded: ${denied.message}")
            throw denied
        }
    }

    private fun withoutAppCredentials(request: Request, declared: Set<String>, moved: Boolean): Request {
        val foreign = CREDENTIALS.filter { name ->
            request.header(name) != null && (moved || declared.none { it.equals(name, ignoreCase = true) })
        }
        return if (foreign.isEmpty()) request else request.newBuilder().apply { foreign.forEach(::removeHeader) }.build()
    }

    private fun isValid(name: String, value: String): Boolean =
        tokenName.matches(name) && value.length <= MAX_HEADER_CHARS && value.all { it == '\t' || it in ' '..'~' }

    companion object {
        private const val MAX_URLS = 512
        private const val MAX_HEADER_CHARS = 4096
        private const val LOAD_WAIT_MILLIS = 5_000L
        private const val OWNER_MARK = "neri-mod="
        private const val PLAYLIST_MARK = "neri-mod-list="
        private val CREDENTIALS = listOf("Cookie", "Authorization")
        private val tokenName = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")

        /** 由播放器和 OkHttp 自己维护，改动会破坏断点续传和解压 */
        private val MANAGED = setOf("host", "range", "content-length", "connection", "accept-encoding", "transfer-encoding")

        /** 这个请求是替模组发的，不要带上用户在平台的登录信息 */
        fun isForMod(request: Request): Boolean = request.tag(Passage::class.java) != null

        /**
         * 封面会存进歌单，播放地址也可能隔很久才用，都要认得出是谁给的，所以把模组标识写在地址的片段里
         *
         * 片段不会发给服务器，不认识它的旧版本和电脑版照常显示
         */
        internal fun markOwner(url: String, modId: String): String = "${withoutFragment(url)}#$OWNER_MARK$modId"

        /**
         * 播放列表只是一张清单，真正的声音在它列出的地址里，由播放器逐个去取。标识写进片段，播放器会把它带到每个请求上
         *
         * 播放器看路径和类型决定是不是播放列表，这里宁可多认几个：别的文件多一个片段没有影响。不像播放列表时返回空
         */
        internal fun markPlaylist(url: HttpUrl, mimeType: String?, modId: String): String? {
            val listed = "mpegurl" in mimeType.orEmpty().lowercase() || url.pathSegments.any { "m3u8" in it.lowercase() }
            return if (listed) url.newBuilder().fragment("$PLAYLIST_MARK$modId").build().toString() else null
        }

        internal fun withoutFragment(url: String): String = url.substringBefore('#')

        private fun owner(fragment: String?, mark: String): String? =
            fragment?.takeIf { it.startsWith(mark) }?.substring(mark.length)?.substringBefore('&')
    }
}
