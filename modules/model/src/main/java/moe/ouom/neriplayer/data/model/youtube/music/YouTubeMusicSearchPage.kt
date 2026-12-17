package moe.ouom.neriplayer.data.model.youtube.music

data class YouTubeMusicSearchCursor(
    val token: String,
    val locale: YouTubeMusicRequestLocale,
    val visitedTokens: Set<String>,
    /** 结果来自 www.youtube.com, 续页也要回到那里取 */
    val fromYouTubeWeb: Boolean = false
)

data class YouTubeMusicSearchPage<T>(
    val items: List<T>,
    val next: YouTubeMusicSearchCursor? = null
)
