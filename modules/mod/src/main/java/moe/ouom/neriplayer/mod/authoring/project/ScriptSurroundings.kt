package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptMention
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 每个文件给出哪些名字，转手导出的也算在内 */
internal class ScriptExports(files: List<ScriptFile>) {
    private val byPath = files.associateBy(ScriptFile::path)

    /** 说不准时为空：转手导出了一个读不到的文件。js 以外的只有默认导出 */
    fun of(path: String): Set<String>? = of(path, HashSet())

    private fun of(path: String, visited: MutableSet<String>): Set<String>? {
        if (!PackPaths.isScript(path)) return setOf(ScriptLinks.DEFAULT)
        val links = byPath[path]?.links ?: return null
        if (!visited.add(path)) return emptySet()
        return links.passesOn.fold(links.exports as Set<String>?) { all, next ->
            val more = PackPaths.resolve(path, next)?.let { of(it, visited) }
            if (all == null || more == null) null else all + (more - ScriptLinks.DEFAULT)
        }
    }
}

/** 正在写的 [path] 旁边有什么，补全时用来给出文件、名字和文字 */
internal class ScriptSurroundings(val path: String, private val project: ScriptProject, private val language: String, private val files: List<ScriptFile>) {
    val paths: List<String> = (project.paths - path).sorted()
    val settingKeys: List<String> get() = files.filter { it.path == PackPaths.ENTRY && path != PackPaths.ENTRY }.flatMap { it.reading.settingKeys }
    val hosts: List<String> get() = files.filter { it.path != path }.flatMap { file -> file.reading.hosts.map(ScriptMention::name) }

    fun words(): Map<String, String> = project.words(language)

    private val exports = ScriptExports(files)

    /** 从这里引用 [written] 能拿到的名字 */
    fun exports(written: String): Set<String> = PackPaths.resolve(path, written)?.let(exports::of).orEmpty()

    /** 别的脚本里自己写的名字，和它在哪个文件里。转手导出的只算原来那个，不然同一个名字会出现好几次 */
    fun offers(): Sequence<Pair<String, String>> = files.asSequence().filter { it.path != path }
        .flatMap { file -> file.links.exports.asSequence().filter { it != ScriptLinks.DEFAULT && it !in file.links.brought }.map { it to file.path } }
}

/** 写坏的语言文件由 [LinkInspector] 去说，这里当作没有 */
internal fun ScriptProject.words(language: String): Map<String, String> = try {
    ModWords.read(texts.keys, language) { texts.getValue(it) }
} catch (_: ManifestException) {
    emptyMap()
}
