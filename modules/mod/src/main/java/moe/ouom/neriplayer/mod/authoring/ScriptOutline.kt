package moe.ouom.neriplayer.mod.authoring

enum class OutlineKind { Section, Function, Registration, Todo }

/** [line] 从 1 开始，[depth] 为 1 的是上一项里面的内容 */
class OutlineItem(val kind: OutlineKind, val name: String, val line: Int, val depth: Int = 0)

/** 大纲：分节、函数、向应用登记的内容，还有标了 TODO 的地方 */
object ScriptOutline {
    private val section = Regex("""^// -{3,}\s*(.+?)\s*-*$""")
    private val function = Regex("""^(?:export\s+(?:default\s+)?)?(?:async\s+)?(?:function\*?|class)\s+(\w+)""")
    private val constant = Regex("""^(?:export\s+)?(?:const|let|var)\s+(\w+)\s*=\s*(?:async\s*)?(?:\([^)]*\)|\w+)\s*=>""")
    private val registration = Regex("""^(neri|lx)\.([\w.]+)\((?:\{|['"]([^'"]+)['"])?""")
    private val method = Regex("""^ {2}(?:async\s+)?(\w+)(?:\([^)]*\)\s*\{|:\s*(?:async\s*)?(?:\([^)]*\)|\w+)\s*=>)""")
    private val todo = Regex("""(?://|<!--|/\*)\s*TODO:?\s*(.+?)(?:\s*(?:-->|\*/))?$""")

    fun of(text: String): List<OutlineItem> {
        val items = ArrayList<OutlineItem>()
        var registering = false
        text.lineSequence().forEachIndexed { index, line ->
            val found = read(line, index + 1, registering) ?: return@forEachIndexed
            if (found.depth == 0 && found.kind != OutlineKind.Todo) registering = found.kind == OutlineKind.Registration
            items += found
        }
        return items
    }

    private fun read(line: String, number: Int, registering: Boolean): OutlineItem? {
        val note = if ("TODO" in line) todo.find(line) else null
        if (note != null) return OutlineItem(OutlineKind.Todo, note.groupValues[1].trim(), number, depth = if (line.startsWith(' ')) 1 else 0)
        return when (line.firstOrNull()) {
            '/' -> section.find(line)?.let { OutlineItem(OutlineKind.Section, it.groupValues[1], number) }
            ' ' -> if (registering) method.find(line)?.let { OutlineItem(OutlineKind.Function, it.groupValues[1], number, depth = 1) } else null
            null, '}', '*', '\t' -> null
            else -> (function.find(line) ?: constant.find(line))?.let { OutlineItem(OutlineKind.Function, it.groupValues[1], number) }
                ?: registration.find(line)?.let { OutlineItem(OutlineKind.Registration, registrationName(it), number) }
        }
    }

    private fun registrationName(match: MatchResult): String =
        listOf(match.groupValues[2], match.groupValues[3]).filter(String::isNotEmpty).joinToString(" ")
}
