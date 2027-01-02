package moe.ouom.neriplayer.data.settings.appearance

import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors

/** 认不出来的颜色当作没选过 */
object FavoriteHeartColorPreference {
    fun normalize(value: String): String = normalizeHex(value) ?: FavoriteHeartColors.DEFAULT
}
