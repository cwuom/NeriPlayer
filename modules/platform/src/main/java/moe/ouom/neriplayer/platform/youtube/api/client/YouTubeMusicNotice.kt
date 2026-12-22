package moe.ouom.neriplayer.platform.youtube.api.client

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * YouTube Music 没有给内容，只回了一句说明，例如所在地区只对 Premium 会员开放
 *
 * [notice] 是服务端按请求语言写好的原话，可以直接给用户看
 */
class YouTubeMusicNoticeException(val notice: String) : IOException(notice)

/** 浏览页里第一条 messageRenderer 的文字；没有时返回 null */
internal fun JSONObject.youTubeMusicNotice(): String? {
    val tabs = optJSONObject("contents")?.optJSONObject("singleColumnBrowseResultsRenderer")?.optJSONArray("tabs")
    return tabs.objects().firstNotNullOfOrNull { tab ->
        tab.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            .objects().firstNotNullOfOrNull(::sectionNotice)
    }
}

private fun sectionNotice(section: JSONObject): String? {
    val nested = section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents").objects()
    return (sequenceOf(section) + nested).firstNotNullOfOrNull { item ->
        item.optJSONObject("messageRenderer")?.let(::messageText)
    }
}

private fun messageText(message: JSONObject): String? {
    val text = message.optJSONObject("text") ?: return null
    val runs = text.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
    return runs.ifBlank { text.optString("simpleText") }.trim().ifBlank { null }
}

private fun JSONArray?.objects(): Sequence<JSONObject> =
    if (this == null) emptySequence() else (0 until length()).asSequence().mapNotNull(::optJSONObject)
