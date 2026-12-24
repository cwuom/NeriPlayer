package moe.ouom.neriplayer.mod.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.audio.ModStreams
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 账号卡片上除了名字以外的内容，都由模组给出。[expiresAt] 是 [badge] 到什么时候为止 */
@Serializable
data class ModAccountCard(
    val avatarUrl: String? = null, val detail: String? = null, val badge: String? = null, val expiresAt: Long? = null
) {
    /** 过了期的标记不再显示 */
    fun shownBadge(now: Long): String? = badge.takeIf { expiresAt == null || expiresAt > now }

    /** 只换 [fields] 里写了的几项，写成 null 就是去掉。头像由应用去下载，所以只能来自模组获准联网的主机 */
    internal fun with(fields: JsonObject, mod: InstalledMod): ModAccountCard = copy(
        avatarUrl = if (AVATAR in fields) avatar(fields, mod) else avatarUrl,
        detail = if (DETAIL in fields) fields.words(DETAIL, MAX_DETAIL_CHARS) else detail,
        badge = if (BADGE in fields) fields.words(BADGE, MAX_BADGE_CHARS) else badge,
        expiresAt = if (EXPIRES in fields) time(fields) else expiresAt
    )

    internal companion object {
        const val AVATAR = "avatarUrl"
        const val DETAIL = "detail"
        const val BADGE = "badge"
        const val EXPIRES = "expiresAt"
        private const val MAX_DETAIL_CHARS = 80
        private const val MAX_BADGE_CHARS = 16
        private const val MAX_URL_CHARS = 2_048
        private const val MAX_TIME = 32_503_680_000_000.0
        private val spaces = Regex("\\s+")

        private fun avatar(fields: JsonObject, mod: InstalledMod): String? = (fields[AVATAR] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.length <= MAX_URL_CHARS && ModStreams.isAllowed(mod, it) }?.let { ModMedia.markOwner(it, mod.id) }

        private fun time(fields: JsonObject): Long? =
            (fields[EXPIRES] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0.0 && it < MAX_TIME }?.toLong()

        private fun JsonObject.words(name: String, limit: Int): String? = (this[name] as? JsonPrimitive)?.contentOrNull
            ?.replace(spaces, " ")?.trim()?.take(limit)?.takeIf(String::isNotEmpty)
    }
}
