package moe.ouom.neriplayer.data.model.playlist

/**
 * 本地歌单的展示排序字段
 *
 * 排序只改变展示与播放顺序，不改写歌单里保存的自定义顺序；
 * 需要固定下来时由界面显式调用"保存为自定义顺序"
 */
enum class LocalPlaylistSortField(
    val usesPlaybackStats: Boolean,
    val defaultDescending: Boolean
) {
    CUSTOM(usesPlaybackStats = false, defaultDescending = false),
    TITLE(usesPlaybackStats = false, defaultDescending = false),
    ARTIST(usesPlaybackStats = false, defaultDescending = false),
    ALBUM(usesPlaybackStats = false, defaultDescending = false),
    /** 先按专辑，专辑内按碟号和曲目号，整张导入的专辑能保持原本的曲目顺序 */
    TRACK_NUMBER(usesPlaybackStats = false, defaultDescending = false),
    /** 只给文件夹和专辑页用，歌单里的歌不一定有文件 */
    FILE_NAME(usesPlaybackStats = false, defaultDescending = false),
    DURATION(usesPlaybackStats = false, defaultDescending = false),
    DATE_ADDED(usesPlaybackStats = false, defaultDescending = true),
    PLAY_COUNT(usesPlaybackStats = true, defaultDescending = true),
    LISTEN_TIME(usesPlaybackStats = true, defaultDescending = true),
    LAST_PLAYED(usesPlaybackStats = true, defaultDescending = true)
}

data class LocalPlaylistSortOrder(
    val field: LocalPlaylistSortField,
    val descending: Boolean
) {
    /** 只有原始自定义顺序允许拖动，反转后的视图拖动结果不直观 */
    val isCustomOrder: Boolean
        get() = this.field == LocalPlaylistSortField.CUSTOM && !descending

    fun encode(): String = "${field.name}:${if (descending) DESCENDING else ASCENDING}"

    companion object {
        private const val ASCENDING = "asc"
        private const val DESCENDING = "desc"

        val Default = LocalPlaylistSortOrder(LocalPlaylistSortField.CUSTOM, descending = false)

        fun defaultFor(field: LocalPlaylistSortField) =
            LocalPlaylistSortOrder(field, field.defaultDescending)

        /** 未知字段按默认处理，避免新版本写入的值让旧版本崩溃 */
        fun decode(raw: String?): LocalPlaylistSortOrder = decodeOrNull(raw) ?: Default

        /** 默认顺序不是 [Default] 的页面用这个，认不出来的值由调用方换成自己的默认 */
        fun decodeOrNull(raw: String?): LocalPlaylistSortOrder? {
            val parts = raw?.split(':') ?: return null
            if (parts.size != 2) return null
            val field = LocalPlaylistSortField.entries.firstOrNull { it.name == parts[0] } ?: return null
            val descending = when (parts[1]) {
                DESCENDING -> true
                ASCENDING -> false
                else -> return null
            }
            return LocalPlaylistSortOrder(field, descending)
        }
    }
}
