package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.audio.stream.ModAnswers
import moe.ouom.neriplayer.mod.audio.stream.ModLevel
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.NetworkScope
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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

/** 模组没有给地址，也没有说为什么。多半是没有这一档音质 */
internal class NoAddressException : IOException("no playable url")

/** 核对模组给出的播放地址，并交代 [owners] 这些地址归谁、要带什么请求头 */
internal class ModStreams(private val owners: ModMedia, private val noting: (modId: String) -> (String) -> Unit) {
    /**
     * [route] 说明同一个模组里音频是从哪条路来的，不同来源的文件字节不同，缓存不能接在一起
     *
     * [levels] 是这个音源自己声明的档位，换源得到的地址只说得出四个通用的
     */
    fun read(
        mod: InstalledMod, answer: JsonElement, wanted: ModLevel, route: String = "", levels: ModLevels? = null, cacheKey: (ModLevel) -> String
    ): ModStream {
        val fields = when (answer) {
            is JsonObject -> answer
            is JsonPrimitive -> JsonObject(mapOf("url" to answer))
            else -> throw NoAddressException()
        }
        val declared = listOf(fields["url"]) + (fields["urls"] as? JsonArray).orEmpty()
        val urls = declared.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter(String::isNotBlank)
            .map(ModMedia::withoutFragment).distinct().take(MAX_ADDRESSES)
        if (urls.isEmpty()) throw NoAddressException()
        val mimeType = fields.text("mimeType")?.takeIf { it.startsWith("audio/") || it.startsWith("application/") }
        val playlists = LinkedHashSet<String>()
        val media = urls.map { url ->
            ModMedia.markPlaylist(requireAllowed(mod, url), mimeType, mod.id)?.also(playlists::add)
                ?: ModMedia.markOwner(url, mod.id)
        }
        owners.remember(media, mod.id, fields["headers"] as? JsonObject)
        val said = fields.text("quality")
        val quality = levels?.find(said) ?: ModQuality.find(said)?.let(ModLevels::common) ?: wanted
        val answers = ModAnswers(mod, noting(mod.id))
        val preview = answers.preview(fields["preview"])
        val (notice, action) = answers.notice(fields["notice"])
        return ModStream(
            url = media.first(),
            candidateUrls = media.drop(1),
            playlistUrls = playlists,
            mimeType = mimeType,
            durationMs = ModSongs.durationMillis(fields).takeIf { it > 0 },
            quality = quality.key,
            sourceName = mod.manifest.name,
            cacheKey = cacheKey(quality),
            origin = if (route.isEmpty()) mod.id else "${mod.id}/$route",
            preview = preview,
            notice = notice,
            action = action,
            choices = levels?.takeIf(ModLevels::named)?.options(answers.available(fields), quality).orEmpty(),
            file = answers.file(fields),
            format = answers.format(fields)
        )
    }

    companion object {
        /** 一首歌最多留这么多个地址，前面的都取不到时后面的多半也取不到 */
        private const val MAX_ADDRESSES = 16

        /** `.invalid` 是应用内部地址的保留后缀，请求它会带上用户自己的服务器凭据 */
        private const val RESERVED_SUFFIX = ".invalid"

        fun isAllowed(mod: InstalledMod, url: String): Boolean =
            try {
                requireAllowed(mod, url)
                true
            } catch (_: IOException) {
                false
            }

        private fun requireAllowed(mod: InstalledMod, url: String): HttpUrl {
            val parsed = url.toHttpUrlOrNull() ?: throw IOException("not an http(s) url: ${url.take(120)}")
            if (parsed.host.endsWith(RESERVED_SUFFIX)) throw IOException("reserved host: ${parsed.host}")
            try {
                NetworkScope.of(mod).requireAllowed(parsed)
                return parsed
            } catch (denied: ModDeniedException) {
                throw IOException(denied.message)
            }
        }
    }
}
