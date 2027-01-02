package moe.ouom.neriplayer.data.settings.appearance

import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors

/** 认不出来的颜色当作没选过 */
object FavoriteHeartColorPreference {
    fun normalize(value: String): String =
        if (value == FavoriteHeartColors.THEME) value else normalizeHex(value) ?: FavoriteHeartColors.DEFAULT
}
