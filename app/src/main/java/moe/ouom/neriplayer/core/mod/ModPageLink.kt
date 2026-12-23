package moe.ouom.neriplayer.core.mod

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.mod.manifest.ModPageTarget

/** 打开哪个模组的哪一页。写进导航地址里，界面重建以后还是这一页 */
@Serializable
internal data class ModPageLink(val modId: String, val target: ModPageTarget) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    /** 这个歌单是哪一次登录看到的。从播放队列回来时，登录着的可能已经是另一个账号。没写就是现在这一次 */
    val seenBy: String? get() = (target.playlist?.get(SEEN_BY) as? JsonPrimitive)?.contentOrNull

    fun seenBy(signIn: String?): ModPageLink {
        val playlist = target.playlist?.takeIf { signIn != null } ?: return this
        return copy(target = target.copy(playlist = JsonObject(playlist + (SEEN_BY to JsonPrimitive(signIn)))))
    }

    companion object {
        private const val SEEN_BY = "seenBy"

        fun decode(text: String): ModPageLink? = try {
            Json.decodeFromString(serializer(), text)
        } catch (_: SerializationException) {
            null
        }
    }
}
