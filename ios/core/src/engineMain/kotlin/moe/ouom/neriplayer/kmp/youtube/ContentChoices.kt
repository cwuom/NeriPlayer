package moe.ouom.neriplayer.kmp.youtube

import moe.ouom.neriplayer.engine.youtube.CatalogRules

/** 平台内容的偏好。[player] 是先用哪个客户端取 YouTube 的音频，留空时自动 */
data class ContentChoices(val usesYouTube: Boolean = true, val youtube: CatalogRules = CatalogRules(), val player: String = "") {
    /** 关掉 YouTube 后它的封面也不去取，本地歌单和听过的歌里的也一样 */
    internal fun allowsCover(address: String): Boolean = usesYouTube || COVER_HOSTS.none { it in address }

    private companion object {
        val COVER_HOSTS = listOf(".ytimg.com/", ".ggpht.com/", "lh3.googleusercontent.com/", "yt3.googleusercontent.com/")
    }
}

internal class YouTubeRules(private val current: () -> ContentChoices) : YouTubePreferences {
    override val isEnabled: Boolean get() = current().usesYouTube
    override val language: String get() = current().youtube.language
    override val country: String get() = current().youtube.country
    override val player: String get() = current().player

    override fun filter(json: String): String = current().youtube.filter(json)
}
