package moe.ouom.neriplayer.platform.bilibili.api.search

private val HIGHLIGHT_TAGS = Regex("""(?i)</?em\b[^>]*>""")

/** 搜索结果里的文字带着标出搜索词的标签和网页转义符，这里换回平常的文字 */
fun plainBiliSearchText(raw: String): String = raw.replace(HIGHLIGHT_TAGS, "")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&#39;", "'")
    .replace("&#x27;", "'", ignoreCase = true)
    .replace("&nbsp;", "\u00a0")
    .replace("&amp;", "&")
