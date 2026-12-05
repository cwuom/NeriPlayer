package moe.ouom.neriplayer.core.update

/** [bullet] 区分列表条目和前言之类的段落，摘要里只有列表条目算作改动 */
internal data class AppUpdateNoteItem(val text: String, val bullet: Boolean)

internal data class AppUpdateNoteSection(val title: String, val items: List<AppUpdateNoteItem>)

/** 摘要只放前几条，[hiddenCount] 是没放进去的条数，避免让人以为只有这些改动 */
internal data class AppUpdateNoteSummary(val lines: List<String>, val hiddenCount: Int)

/**
 * Reads the Markdown release notes into sections. Only headings, bullets and paragraphs are
 * kept; the commit list and build metadata appended by the release workflow are dropped.
 */
internal object AppUpdateNotes {
    private val stopHeadings = listOf("commits", "build metadata", "full changelog")
    // GitHub 自动生成的说明里这两个是模板标题，本身不是改动
    private val containerHeadings = setOf("what's changed")
    private val acknowledgementHeadings = setOf("new contributors")
    private val heading = Regex("^#{2,4}\\s+")
    private val bullet = Regex("^[*-]\\s+")
    private val link = Regex("\\[([^]]+)]\\([^)]+\\)")
    // 只认 GitHub 生成的 PR 条目和首次贡献句式（链接指向 PR），手写条目里的作者和链接原样保留
    private val pullRequestSuffix = Regex("\\s+by @\\S+ in https://github\\.com/\\S+/pull/\\d+$")
    private val firstContributionSuffix = Regex("(made their first contribution) in https://github\\.com/\\S+/pull/\\d+$")
    private val referenceSuffix = Regex("\\s*[（(][^（）()]*#\\d+[^（）()]*[）)]\\s*$")

    fun parse(body: String): List<AppUpdateNoteSection> {
        val sections = mutableListOf<AppUpdateNoteSection>()
        var title = ""
        var items = mutableListOf<AppUpdateNoteItem>()
        fun flush() {
            if (items.isNotEmpty()) sections += AppUpdateNoteSection(title, items)
            items = mutableListOf()
        }
        for (raw in body.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith("# ") -> Unit
                heading.containsMatchIn(line) || line.startsWith("**Full Changelog") -> {
                    flush()
                    title = clean(line.replace(heading, ""))
                    val key = normalized(title)
                    if (stopHeadings.any { key.contains(it) }) return sections
                    if (key in containerHeadings) title = ""
                }
                else -> items += AppUpdateNoteItem(clean(line.replace(bullet, "")), bullet.containsMatchIn(line))
            }
        }
        flush()
        return sections
    }

    /**
     * 有两个以上分节标题时用标题概括，标题外的列表条目按原位置保留、前言段落不算；
     * 否则用前几条变更。致谢分节不算改动
     */
    fun summarize(sections: List<AppUpdateNoteSection>, limit: Int = 4): AppUpdateNoteSummary {
        val changes = sections.filterNot { normalized(it.title) in acknowledgementHeadings }
        val lines = if (changes.count { it.title.isNotBlank() } >= 2) {
            changes.flatMap { section ->
                if (section.title.isBlank()) {
                    section.items.filter { it.bullet }.map { it.text }
                } else {
                    listOf(section.title.replace(referenceSuffix, ""))
                }
            }
        } else {
            changes.flatMap { section -> section.items.map { it.text } }
        }.filter(String::isNotBlank)
        return AppUpdateNoteSummary(lines.take(limit), (lines.size - limit).coerceAtLeast(0))
    }

    private fun normalized(title: String): String = title.lowercase().replace('’', '\'')

    private fun clean(text: String): String = text
        .replace(link, "$1")
        .replace("**", "")
        .replace("`", "")
        .replace(pullRequestSuffix, "")
        .replace(firstContributionSuffix, "$1")
        .trim()
}
