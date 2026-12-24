package moe.ouom.neriplayer.kmp.youtube

import moe.ouom.neriplayer.engine.youtube.CatalogRules

/** 平台内容的偏好。[player] 是先用哪个客户端取 YouTube 的音频，留空时自动 */
data class ContentChoices(val usesYouTube: Boolean = true, val youtube: CatalogRules = CatalogRules(), val player: String = "")

internal class YouTubeRules(private val current: () -> ContentChoices) : YouTubePreferences {
    override val isEnabled: Boolean get() = current().usesYouTube
    override val language: String get() = current().youtube.language
    override val country: String get() = current().youtube.country
    override val player: String get() = current().player

    override fun filter(json: String): String = current().youtube.filter(json)
}
