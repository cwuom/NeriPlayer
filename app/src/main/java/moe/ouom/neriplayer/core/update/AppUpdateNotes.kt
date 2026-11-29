package moe.ouom.neriplayer.core.update

internal data class AppUpdateNoteSection(val title: String, val items: List<String>)

/**
 * Reads the Markdown release notes into sections. Only headings, bullets and paragraphs are
 * kept; the commit list and build metadata appended by the release workflow are dropped.
 */
internal object AppUpdateNotes {
    private val stopHeadings = listOf("commits", "build metadata", "full changelog")
    private val heading = Regex("^#{2,4}\\s+")
    private val bullet = Regex("^[*-]\\s+")
    private val link = Regex("\\[([^]]+)]\\([^)]+\\)")
    private val pullRequestSuffix = Regex("\\s+by @\\S+ in https://\\S+$")
    private val referenceSuffix = Regex("\\s*[（(][^（）()]*#\\d+[^（）()]*[）)]\\s*$")

    fun parse(body: String): List<AppUpdateNoteSection> {
        val sections = mutableListOf<AppUpdateNoteSection>()
        var title = ""
        var items = mutableListOf<String>()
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
                    if (stopHeadings.any { title.lowercase().contains(it) }) return sections
                }
                else -> items += clean(line.replace(bullet, ""))
            }
        }
        flush()
        return sections
    }

    /** 弹窗只放几条：有分节标题就用标题，否则用前几条变更 */
    fun headlines(sections: List<AppUpdateNoteSection>, limit: Int = 4): List<String> {
        val titled = sections.filter { it.title.isNotBlank() }
        val lines = if (titled.size >= 2) {
            titled.map { it.title.replace(referenceSuffix, "") }
        } else {
            sections.flatMap { it.items }
        }
        return lines.filter(String::isNotBlank).take(limit)
    }

    private fun clean(text: String): String = text
        .replace(link, "$1")
        .replace("**", "")
        .replace("`", "")
        .replace(pullRequestSuffix, "")
        .trim()
}
