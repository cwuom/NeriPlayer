package moe.ouom.neriplayer.ui.screen.mod.editor.files

/** 一行有没有变。[Gap] 是省略掉的没变的部分 */
internal enum class ModDiffKind { Same, Added, Removed, Gap }

internal class ModDiffLine(val kind: ModDiffKind, val text: String)

/** 两份文字差在哪里，按行比 */
internal class ModLineDiff(before: String, after: String) {
    private val old = linesOf(before)
    private val new = linesOf(after)
    private val head = old.indices.takeWhile { it < new.size && old[it] == new[it] }.size
    private val tail = (0 until minOf(old.size, new.size) - head).takeWhile { old[old.lastIndex - it] == new[new.lastIndex - it] }.size
    private val all: List<ModDiffLine> = buildList {
        old.subList(0, head).forEach { add(ModDiffLine(ModDiffKind.Same, it)) }
        addAll(middle(old.subList(head, old.size - tail), new.subList(head, new.size - tail)))
        old.subList(old.size - tail, old.size).forEach { add(ModDiffLine(ModDiffKind.Same, it)) }
    }
    val added: Int = all.count { it.kind == ModDiffKind.Added }
    val removed: Int = all.count { it.kind == ModDiffKind.Removed }

    /** 改动和前后几行，隔得远的中间省略 */
    val shown: List<ModDiffLine> by lazy {
        val near = BooleanArray(all.size)
        all.forEachIndexed { index, line ->
            if (line.kind != ModDiffKind.Same) for (at in maxOf(0, index - CONTEXT)..minOf(all.lastIndex, index + CONTEXT)) near[at] = true
        }
        buildList {
            for ((index, line) in all.withIndex()) {
                if (near[index]) add(line) else if (index == 0 || near[index - 1]) add(ModDiffLine(ModDiffKind.Gap, ""))
            }
        }
    }

    /** 空文件一行都没有，不是有一个空行 */
    private fun linesOf(text: String): List<String> = if (text.isEmpty()) emptyList() else text.trimEnd('\n').lines()

    /** 中间那一段找最长的公共部分。两边都很长时太费时间，整段算换掉 */
    private fun middle(old: List<String>, new: List<String>): List<ModDiffLine> {
        if (old.size.toLong() * new.size > MAX_CELLS) return old.map { ModDiffLine(ModDiffKind.Removed, it) } + new.map { ModDiffLine(ModDiffKind.Added, it) }
        val common = Array(old.size + 1) { IntArray(new.size + 1) }
        for (i in old.indices.reversed()) for (j in new.indices.reversed()) {
            common[i][j] = if (old[i] == new[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        return walk(old, new, common)
    }

    private fun walk(old: List<String>, new: List<String>, common: Array<IntArray>): List<ModDiffLine> = buildList {
        var (i, j) = 0 to 0
        while (i < old.size || j < new.size) when {
            i < old.size && j < new.size && old[i] == new[j] -> add(ModDiffLine(ModDiffKind.Same, old[i++])).also { j++ }
            j == new.size || i < old.size && common[i + 1][j] >= common[i][j + 1] -> add(ModDiffLine(ModDiffKind.Removed, old[i++]))
            else -> add(ModDiffLine(ModDiffKind.Added, new[j++]))
        }
    }

    private companion object {
        const val CONTEXT = 2
        const val MAX_CELLS = 2_000_000L
    }
}
