package moe.ouom.neriplayer.core.mod

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.manifest.ModPageTarget

/** 打开哪个模组的哪一页。写进导航地址里，界面重建以后还是这一页 */
@Serializable
internal data class ModPageLink(val modId: String, val target: ModPageTarget) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): ModPageLink? = try {
            Json.decodeFromString(serializer(), text)
        } catch (_: SerializationException) {
            null
        }
    }
}
