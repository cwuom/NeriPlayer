package moe.ouom.neriplayer.data.model.settings.appearance

/**
 * 红心标记的判定口径：歌曲在哪个收藏里亮起红心。
 *
 * [LOCAL] 只看「我喜欢的音乐」本地收藏；[NETEASE] 只看官方网易云红心；
 * [BOTH] 两者任一满足即亮，覆盖模组（洛雪脚本）音源与官方账号两种来源。
 */
enum class FavoriteHeartSource(val storageValue: String) {
    LOCAL("local"),
    NETEASE("netease"),
    BOTH("both");

    companion object {
        const val DEFAULT_STORAGE_VALUE = "both"

        fun fromStorage(value: String?): FavoriteHeartSource =
            entries.firstOrNull { it.storageValue == value } ?: BOTH
    }
}

/** 红心标记的默认颜色与预设色板。颜色统一为 6 位大写 HEX（不含 #）。 */
object FavoriteHeartStyleDefaults {
    /** 经典网易云红 */
    const val DEFAULT_COLOR_HEX = "FF3B00"

    /** 预设色板：经典红、柔红、亮红、樱花粉、白 */
    val PRESET_COLORS = listOf("FF3B00", "FF5252", "FF1744", "FF5C8A", "FFFFFF")
}
