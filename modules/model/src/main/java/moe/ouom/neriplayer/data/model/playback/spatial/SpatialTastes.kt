package moe.ouom.neriplayer.data.model.playback.spatial

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 每副耳机各记一套调整；没单独调过的用 [shared] */
data class SpatialTastes(val shared: SpatialTaste = SpatialTaste(), val own: Map<String, SpatialTaste> = emptyMap()) {
    fun of(headphones: String?): SpatialTaste = own[headphones] ?: shared

    /** 没接耳机时改的是大家共用的那套。耳机太多时丢掉最久没调过的 */
    fun with(headphones: String?, taste: SpatialTaste): SpatialTastes {
        if (headphones == null) return copy(shared = taste)
        val kept = (own - headphones).entries.toList().takeLast(MOST_HEADPHONES - 1)
        return copy(own = kept.associate { it.key to it.value } + (headphones to taste))
    }

    /** 头的大小和耳机无关，量好以后每一套都用它 */
    fun withHead(head: Float): SpatialTastes = SpatialTastes(shared.copy(head = head), own.mapValues { it.value.copy(head = head) })

    private companion object {
        const val MOST_HEADPHONES = 20
    }
}

/** 共用的那套放在最外层，每副耳机的放在 headphones 里，以前存的直接就是共用的那套 */
object SpatialTastesCodec {
    private const val HEADPHONES = "headphones"
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val owned = MapSerializer(String.serializer(), SpatialTaste.serializer())

    fun encode(tastes: SpatialTastes): String {
        val shared = json.encodeToJsonElement(SpatialTaste.serializer(), tastes.shared.normalized()).jsonObject
        val own = tastes.own.mapValues { it.value.normalized() }
        return JsonObject(if (own.isEmpty()) shared else shared + (HEADPHONES to json.encodeToJsonElement(owned, own))).toString()
    }

    /** 哪一部分读不出来，哪一部分就用默认值 */
    fun decode(raw: String?): SpatialTastes {
        val root = attempt { json.parseToJsonElement(raw.orEmpty().ifBlank { "{}" }).jsonObject } ?: return SpatialTastes()
        val shared = attempt { json.decodeFromJsonElement(SpatialTaste.serializer(), root) } ?: SpatialTaste()
        val own = root[HEADPHONES]?.let { saved -> attempt { json.decodeFromJsonElement(owned, saved) } }.orEmpty()
        return SpatialTastes(shared.normalized(), own.mapValues { it.value.normalized() })
    }

    /** 不是 JSON、类型不对，抛的都是这一种 */
    private fun <T> attempt(read: () -> T): T? = try {
        read()
    } catch (_: IllegalArgumentException) {
        null
    }
}
