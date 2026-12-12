package moe.ouom.neriplayer.data.model.settings.playback

enum class FavoriteTarget {
    LOCAL,
    NETEASE,
    BOTH;

    companion object {
        fun fromStorage(value: String?): FavoriteTarget = entries.firstOrNull { it.name == value } ?: LOCAL
    }
}
