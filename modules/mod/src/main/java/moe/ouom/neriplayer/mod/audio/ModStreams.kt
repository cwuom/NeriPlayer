package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.NetworkScope
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/** 音质档位。模组看到的是四个稳定的名字，应用内部沿用网易云的档位键 */
enum class ModQuality(val id: String, val key: String, val lx: String) {
    Standard("standard", "standard", "128k"),
    High("high", "exhigh", "320k"),
    Lossless("lossless", "lossless", "flac"),
    HiRes("hires", "hires", "flac24bit");

    companion object {
        fun ofPreference(key: String): ModQuality = when (key.trim().lowercase()) {
            "standard" -> Standard
            "higher", "exhigh", "" -> High
            "lossless" -> Lossless
            else -> HiRes
        }

        fun find(id: String?): ModQuality? = entries.firstOrNull { it.id == id }

        /** 从用户想要的档位开始往下排，来源没有声明的跳过；全都更高时用最低的那一档 */
        fun candidates(wanted: ModQuality, supported: (ModQuality) -> Boolean): List<ModQuality> {
            val available = entries.filter(supported)
            return available.filter { it <= wanted }.reversed().ifEmpty { available.take(1) }
        }
    }
}

/** 核对模组给出的播放地址，并把它要求的请求头交给 [headers] */
internal class ModStreams(private val headers: ModStreamHeaders) {
    fun read(mod: InstalledMod, answer: JsonElement, wanted: ModQuality, cacheKey: (ModQuality) -> String): ModStream {
        val fields = when (answer) {
            is JsonObject -> answer
            is JsonPrimitive -> JsonObject(mapOf("url" to answer))
            else -> throw IOException("no playable url")
        }
        val declared = listOf(fields["url"]) + (fields["urls"] as? JsonArray).orEmpty()
        val urls = declared.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter(String::isNotBlank).distinct()
        if (urls.isEmpty()) throw IOException("no playable url")
        urls.forEach { requireAllowed(mod, it) }
        (fields["headers"] as? JsonObject)?.let { headers.remember(urls, it) }
        val quality = ModQuality.find(fields.text("quality")) ?: wanted
        return ModStream(
            url = urls.first(),
            candidateUrls = urls.drop(1),
            mimeType = fields.text("mimeType")?.takeIf { it.startsWith("audio/") || it.startsWith("application/") },
            durationMs = ModSongs.durationMillis(fields).takeIf { it > 0 },
            quality = quality.key,
            sourceName = mod.manifest.name,
            cacheKey = cacheKey(quality)
        )
    }

    companion object {
        /** `.invalid` 是应用内部地址的保留后缀，请求它会带上用户自己的服务器凭据 */
        private const val RESERVED_SUFFIX = ".invalid"

        fun isAllowed(mod: InstalledMod, url: String): Boolean =
            try {
                requireAllowed(mod, url)
                true
            } catch (_: IOException) {
                false
            }

        private fun requireAllowed(mod: InstalledMod, url: String) {
            val parsed = url.toHttpUrlOrNull() ?: throw IOException("not an http(s) url: ${url.take(120)}")
            if (parsed.host.endsWith(RESERVED_SUFFIX)) throw IOException("reserved host: ${parsed.host}")
            try {
                NetworkScope.of(mod).requireAllowed(parsed)
            } catch (denied: ModDeniedException) {
                throw IOException(denied.message)
            }
        }
    }
}

/**
 * 给模组返回的播放地址补请求头
 *
 * 装在应用共用的客户端上，但只认登记过的完整地址。没有登记任何地址时是一次 volatile 读
 */
class ModStreamHeaders : Interceptor {
    private val known = object : LinkedHashMap<String, Map<String, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Map<String, String>>) = size > MAX_URLS
    }

    @Volatile
    private var used = false

    internal fun remember(urls: List<String>, declared: JsonObject) {
        val headers = declared.mapNotNull { (name, value) ->
            val text = (value as? JsonPrimitive)?.takeIf { it != JsonNull }?.contentOrNull
            if (text == null || name.lowercase() in MANAGED || !isValid(name, text)) null else name to text
        }.toMap()
        if (headers.isEmpty()) return
        synchronized(known) {
            urls.forEach { url -> url.toHttpUrlOrNull()?.let { known[it.toString()] = headers } }
        }
        used = true
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!used) return chain.proceed(chain.request())
        val headers = synchronized(known) { known[chain.request().url.toString()] }
            ?: return chain.proceed(chain.request())
        val builder = chain.request().newBuilder()
        headers.forEach { (name, value) -> builder.header(name, value) }
        return chain.proceed(builder.build())
    }

    private fun isValid(name: String, value: String): Boolean =
        tokenName.matches(name) && value.length <= MAX_HEADER_CHARS && value.all { it == '\t' || it in ' '..'~' }

    private companion object {
        const val MAX_URLS = 64
        const val MAX_HEADER_CHARS = 4096
        val tokenName = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")

        /** 由播放器和 OkHttp 自己维护，改动会破坏断点续传和解压 */
        val MANAGED = setOf("host", "range", "content-length", "connection", "accept-encoding", "transfer-encoding")
    }
}
