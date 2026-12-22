package moe.ouom.neriplayer.platform.youtube.api.client

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

private const val PREMIUM_PAGE_ID = "SPunlimited"

/**
 * 服务端代替内容回的一句说明，例如所在地区只对 Premium 会员开放
 *
 * [text] 是服务端按请求语言写好的原话，可以直接给用户看。
 * 说明里的按钮通往登录或开通会员时 [signInCanHelp] 才为 true，“所在地区不提供服务”这类说明登录了也没用
 */
data class YouTubeMusicNotice(val text: String, val signInCanHelp: Boolean = false)

/** YouTube Music 没有给内容，只回了 [notice] */
class YouTubeMusicNoticeException(val notice: YouTubeMusicNotice) : IOException(notice.text)

/** 浏览页里第一条有文字的 messageRenderer；没有时返回 null */
internal fun JSONObject.youTubeMusicNotice(): YouTubeMusicNotice? {
    val tabs = optJSONObject("contents")?.optJSONObject("singleColumnBrowseResultsRenderer")?.optJSONArray("tabs")
    return tabs.objects().firstNotNullOfOrNull { tab ->
        tab.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            .objects().firstNotNullOfOrNull(::sectionNotice)
    }
}

private fun sectionNotice(section: JSONObject): YouTubeMusicNotice? {
    val nested = section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents").objects()
    return (sequenceOf(section) + nested).firstNotNullOfOrNull { item ->
        item.optJSONObject("messageRenderer")?.let { message ->
            messageText(message)?.let { YouTubeMusicNotice(it, message.leadsToAccount()) }
        }
    }
}

private fun JSONObject.leadsToAccount(): Boolean {
    val button = optJSONObject("button")?.optJSONObject("buttonRenderer") ?: return false
    val target = button.optJSONObject("command") ?: button.optJSONObject("navigationEndpoint") ?: return false
    return target.has("signInEndpoint") || target.optJSONObject("browseEndpoint")?.optString("browseId") == PREMIUM_PAGE_ID
}

private fun messageText(message: JSONObject): String? {
    val text = message.optJSONObject("text") ?: return null
    val runs = text.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
    return runs.ifBlank { text.optString("simpleText") }.trim().ifBlank { null }
}

private fun JSONArray?.objects(): Sequence<JSONObject> =
    if (this == null) emptySequence() else (0 until length()).asSequence().mapNotNull(::optJSONObject)
