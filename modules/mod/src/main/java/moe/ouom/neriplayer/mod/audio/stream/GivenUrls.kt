package moe.ouom.neriplayer.mod.audio.stream

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.mod.audio.ModMedia

/**
 * 最近给出去的地址
 *
 * 告诉模组哪个地址不能用了的时候，只还给它自己给过的。别处来的地址里可能有它不该看到的东西
 */
internal class GivenUrls {
    private val owners = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, String>) = size > MAX_URLS
    }

    fun remember(modId: String, stream: ModStream) = synchronized(owners) {
        (stream.candidateUrls + stream.url).forEach { url -> owners[ModMedia.withoutFragment(url)] = modId }
    }

    fun describe(modId: String, rejected: ModRejectedUrl): JsonObject? {
        val url = ModMedia.withoutFragment(rejected.url)
        if (synchronized(owners) { owners[url] } != modId) return null
        return buildJsonObject {
            put("url", url)
            put("status", rejected.status?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    private companion object {
        const val MAX_URLS = 64
    }
}
