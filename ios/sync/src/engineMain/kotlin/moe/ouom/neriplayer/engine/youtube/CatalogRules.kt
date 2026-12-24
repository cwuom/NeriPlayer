package moe.ouom.neriplayer.engine.youtube

import java.util.Locale
import java.util.TimeZone
import moe.ouom.neriplayer.common.locale.RegionSignals
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeCatalogPolicy
import moe.ouom.neriplayer.data.model.youtube.music.youtubeContentCountryCodes
import moe.ouom.neriplayer.data.model.youtube.music.youtubeContentLanguageTags
import moe.ouom.neriplayer.platform.youtube.api.parser.filterCatalogItems
import org.json.JSONObject

/** 向 YouTube 要哪种语言、哪个地区的内容，以及不想看到什么。语言和地区留空时跟着系统走 */
data class CatalogRules(
    override val languageTag: String = "",
    override val countryCode: String = "",
    override val hideExplicit: Boolean = false,
    override val hideMusicVideos: Boolean = false
) : YouTubeCatalogPolicy {
    /** 实际用的语言和地区 */
    val language: String get() = resolveLocale(Locale.getDefault()).hl
    val country: String get() = resolveLocale(Locale.getDefault()).gl

    /** 去掉不想看的条目，[json] 是接口的响应原文 */
    fun filter(json: String): String {
        if (!hideExplicit && !hideMusicVideos) return json
        val root = JSONObject(json)
        return if (root.filterCatalogItems(this) == 0) json else root.toString()
    }

    companion object {
        val languageTags: List<String> = youtubeContentLanguageTags
        val countryCodes: List<String> = youtubeContentCountryCodes

        /** 没有自己选使用地区时，按系统语言、地区和时区判断是不是海外用户。iOS 不让应用知道 SIM 卡是哪里的 */
        fun isInternational(): Boolean = !RegionSignals("", "", Locale.getDefault(), TimeZone.getDefault().id).isMainlandChina
    }
}
