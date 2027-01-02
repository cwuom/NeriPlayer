package moe.ouom.neriplayer.data.model.settings.appearance

/**
 * 歌名旁的红心看哪里的收藏
 *
 * [LOCAL] 只看本机的「我喜欢的音乐」，[NETEASE] 只看网易云账号里的红心，[BOTH] 有一边收藏了就亮
 */
enum class FavoriteHeartSource(val storageValue: String) {
    LOCAL("local"),
    NETEASE("netease"),
    BOTH(FavoriteHeartSource.DEFAULT_STORAGE_VALUE);

    companion object {
        const val DEFAULT_STORAGE_VALUE = "both"

        fun fromStorage(value: String?): FavoriteHeartSource =
            entries.firstOrNull { it.storageValue == value } ?: BOTH
    }
}

/** 红心的颜色，存成不带 # 的 6 位大写 HEX */
object FavoriteHeartColors {
    /** 没有选过颜色：柔和的红，深浅跟着主题走 */
    const val DEFAULT = ""

    /** 默认、网易云的亮红、正红、粉、白 */
    val PRESETS = listOf(DEFAULT, "FF3B00", "FF1744", "FF5C8A", "FFFFFF")
}
