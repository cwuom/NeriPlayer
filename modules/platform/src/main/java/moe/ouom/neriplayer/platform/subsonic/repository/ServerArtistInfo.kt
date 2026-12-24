package moe.ouom.neriplayer.platform.subsonic.repository

/** [biography] 是去掉标记后的纯文本；两项都可能为空，取决于服务器有没有连接外部资料服务 */
data class ServerArtistInfo(val biography: String, val similar: List<ServerArtist>)

// 接口一次最多要这么多；歌手资料取自外部服务，要得越多服务器响应越慢
internal const val RELATED_SONG_COUNT = 50
internal const val RELATED_ARTIST_COUNT = 20

private val LINKS = Regex("<a\\b[^>]*>.*?</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val LINE_BREAKS = Regex("<br\\s*/?>|</p>", RegexOption.IGNORE_CASE)
private val TAGS = Regex("<[^>]+>")
private val BLANK_LINES = Regex("\\s*\\n\\s*")
private val ENTITIES = mapOf("&quot;" to "\"", "&#34;" to "\"", "&#39;" to "'", "&apos;" to "'", "&lt;" to "<", "&gt;" to ">", "&nbsp;" to " ")

/** 外部服务的简介带 HTML，结尾还常有“阅读更多”链接；链接连同文字一起去掉 */
internal fun plainBiography(raw: String): String {
    val text = raw.replace(LINKS, "").replace(LINE_BREAKS, "\n").replace(TAGS, "")
    // &amp; 最后处理，否则 &amp;lt; 会被还原成标记
    return ENTITIES.entries.fold(text) { result, (entity, plain) -> result.replace(entity, plain) }
        .replace("&amp;", "&").replace(BLANK_LINES, "\n").trim()
}
