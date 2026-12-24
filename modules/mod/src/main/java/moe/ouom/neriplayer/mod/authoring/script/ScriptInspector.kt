package moe.ouom.neriplayer.mod.authoring.script

import moe.ouom.neriplayer.mod.authoring.project.LinkInspector
import moe.ouom.neriplayer.mod.authoring.project.ScriptFile
import moe.ouom.neriplayer.mod.authoring.project.ScriptLinks
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.project.words
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.pack.PackPaths

enum class ScriptProblemKind(val severity: Severity) {
    WidePunctuation(Severity.Error),
    Syntax(Severity.Error),
    Manifest(Severity.Error),
    UnknownCall(Severity.Error),

    /** 引用或者读取的文件不在模组里 */
    MissingFile(Severity.Error),

    /** 这种文件不能用 import，要用 `neri.assets` 读 */
    NotImportable(Severity.Error),

    /** 那个文件没有导出这个名字 */
    MissingExport(Severity.Error),

    /** `neri.t` 要的文字，哪种语言里都没有写 */
    UnknownText(Severity.Warning),
    MissingPermission(Severity.Warning),
    MissingHost(Severity.Warning),
    UndeclaredSetting(Severity.Warning),
    UnknownTag(Severity.Warning),
    UnusedPermission(Severity.Hint);

    enum class Severity { Error, Warning, Hint }
}

/** 把 [file] 里的 [from] 到 [to] 换成 [text] */
class ScriptEdit(val from: Int, val to: Int, val text: String, val file: String = PackPaths.ENTRY) {
    internal companion object {
        /** 把 [source] 里引号中从 [at] 开始的路径 [written] 换成 [next]，原来的引号包不住它时一起换掉 */
        fun ofPath(source: String, at: Int, written: String, next: String, file: String): ScriptEdit {
            val old = source[at - 1]
            val quote = PackPaths.quoteFor(next, old)
            val end = at + written.length
            if (quote == old) return ScriptEdit(at, end, next, file)
            // 写到一半时后面还没有引号
            return ScriptEdit(at - 1, if (source.getOrNull(end) == old) end + 1 else end, "$quote$next$quote", file)
        }
    }
}

/** 在 [file] 的第 [line] 行，从 1 开始。[fix] 不为空时可以一键改好，改的可能是另一个文件：少要的权限要加在清单里 */
class ScriptProblem(
    val kind: ScriptProblemKind,
    val detail: String,
    val line: Int,
    val fix: ScriptEdit? = null,
    val manifest: ManifestException? = null,
    val file: String = PackPaths.ENTRY
)

/** 引擎核对语法以后给出的说明，变成一条问题 */
fun syntaxProblem(failure: String): ScriptProblem {
    val at = ScriptPosition.find(failure)
    val message = failure.lineSequence().first().removePrefix("SyntaxError: ")
    return ScriptProblem(ScriptProblemKind.Syntax, message, at?.line ?: 1, file = at?.file ?: PackPaths.ENTRY)
}

/** 不运行代码就能看出来的问题：清单写错、少要了权限、主机没写进名单、接口名字拼错 */
class ScriptInspector(private val api: ScriptApi, private val language: String = "") {
    fun inspect(text: String, reading: ScriptReading): List<ScriptProblem> =
        inspect(ScriptProject.of(text), listOf(ScriptFile(PackPaths.ENTRY, text, reading)))

    /** [files] 是 [project] 里通读过的全部脚本 */
    internal fun inspect(project: ScriptProject, files: List<ScriptFile>): List<ScriptProblem> {
        val entry = files.firstOrNull { it.path == PackPaths.ENTRY } ?: return emptyList()
        return files.mapNotNull(::widePunctuation) + Whole(project, entry, files).inspect().sortedBy { it.kind.severity }
    }

    /** 从网页或聊天里粘贴来的代码经常带着中文标点，一次全部换掉 */
    private fun widePunctuation(file: ScriptFile): ScriptProblem? {
        val fix = WidePunctuation.fix(file.text, file.reading.tokens, file.path) ?: return null
        return ScriptProblem(ScriptProblemKind.WidePunctuation, file.text[fix.from].toString(), lineAt(file.text, fix.from), fix, file = file.path)
    }

    /** 清单只有一份，用到的权限和主机却散在各个文件里，所以要放在一起看 */
    private inner class Whole(private val project: ScriptProject, entry: ScriptFile, private val files: List<ScriptFile>) {
        private val header = Header(entry.text, entry.reading.headerEnd)
        private val settingKeys = entry.reading.settingKeys

        fun inspect(): List<ScriptProblem> {
            val links = LinkInspector(project, files).inspect()
            val manifest = try {
                ModManifestParser.parse(project.entry, language, words = project.words(language))
            } catch (error: ManifestException) {
                return listOf(ScriptProblem(ScriptProblemKind.Manifest, error.detail, header.lineOf(error), manifest = error)) + typos(header) + links
            }
            // 洛雪脚本没有权限声明，接口也不归这里管
            if (manifest.kind != ModKind.Neri) return emptyList()
            return typos(header) + files.flatMap(::unknownCalls) + links + permissions(manifest) + hosts(manifest) + settings() + unused(manifest)
        }

        private fun unknownCalls(file: ScriptFile) = file.reading.unknown.map { mention ->
            val owner = file.text.substring(0, mention.offset).trimEnd('.', '?').takeLastWhile { it.isLetterOrDigit() || it == '.' }
            val fix = nearest(mention.name, api.membersOf(owner).map { it.name.substringAfterLast('.') })
                ?.let { ScriptEdit(mention.offset, mention.offset + mention.name.length, it, file.path) }
            problem(ScriptProblemKind.UnknownCall, "$owner.${mention.name}", file, mention.offset, fix)
        }

        private fun permissions(manifest: ModManifest) = each { it.reading.needs }
            .filter { (file, need) -> need.name !in manifest.permissions && isReached(file, need.owner) }
            .distinctBy { (_, need) -> need.name }
            .map { (file, need) ->
                val hosts = if (need.name == ModPermission.Network.id) each { it.reading.hosts }.map { it.second.name }.distinct() else emptyList()
                val line = (listOf("@permission", need.name) + hosts).joinToString(" ")
                problem(ScriptProblemKind.MissingPermission, need.name, file, need.offset, header.add(line))
            }

        /** 工具函数写了但没有人调用，里面的内容不会执行。默认导出在别处叫什么都行，不去猜 */
        private fun isReached(file: ScriptFile, owner: String?): Boolean =
            owner == null || ScriptLinks.DEFAULT in file.links.exports || files.sumOf { it.reading.names[owner] ?: 0 } != 1

        private fun hosts(manifest: ModManifest): List<ScriptProblem> {
            if (ModPermission.Network.id !in manifest.permissions) return emptyList()
            val rules = manifest.networkHosts.mapNotNull(NetworkRule::parse)
            return each { it.reading.hosts }.distinctBy { it.second.name }.filterNot { (_, mention) -> rules.any { it.covers(mention.name) } }.map { (file, mention) ->
                problem(ScriptProblemKind.MissingHost, mention.name, file, mention.offset, header.append("@permission network", mention.name))
            }
        }

        private fun settings() = each { it.reading.calls }
            .filter { (_, call) -> (call.path == "neri.settings.get" || call.path == "neri.settings.request") && call.first != null && call.first !in settingKeys }
            .distinctBy { it.second.first }
            .map { (file, call) ->
                val declaration = """@setting {"key":"${call.first}","type":"switch","title":"${call.first}","default":true}"""
                problem(ScriptProblemKind.UndeclaredSetting, call.first.orEmpty(), file, call.offset, header.add(declaration))
            }

        /** 只看名字有没有出现过：换个变量名来调用也算用到，宁可漏报 */
        private fun unused(manifest: ModManifest): List<ScriptProblem> {
            // 刚写好清单、代码还没开始写
            if (files.all { it.reading.calls.isEmpty() }) return emptyList()
            val used = each { it.reading.needs }.mapTo(HashSet()) { it.second.name }
            // 音源和钩子只给出播放地址时不用自己请求，主机照样要在名单里
            if (files.any { it.reading.hosts.isNotEmpty() }) used += ModPermission.Network.id
            return manifest.permissions.filterNot { it in used || it == ModPermission.LocalNetwork.id || mentions(it) }.map { id ->
                ScriptProblem(ScriptProblemKind.UnusedPermission, id, header.lineOf("@permission $id"), header.remove("@permission $id"))
            }
        }

        private fun mentions(permission: String): Boolean =
            api.namesNeeding(permission).any { name -> files.any { name in it.reading.names || name in it.reading.properties } }

        private fun <T> each(found: (ScriptFile) -> List<T>): List<Pair<ScriptFile, T>> = files.flatMap { file -> found(file).map { file to it } }

        private fun problem(kind: ScriptProblemKind, detail: String, file: ScriptFile, offset: Int, fix: ScriptEdit?) =
            ScriptProblem(kind, detail, lineAt(file.text, offset), fix, file = file.path)
    }

    private fun typos(header: Header): List<ScriptProblem> = header.tags().mapNotNull { (name, offset) ->
        val base = name.substringBefore(':')
        if (api.tags.any { it.name == base }) return@mapNotNull null
        val nearest = nearest(base, api.tags.map(ApiEntry::name)) ?: return@mapNotNull null
        ScriptProblem(ScriptProblemKind.UnknownTag, name, header.lineAt(offset), ScriptEdit(offset, offset + base.length, nearest))
    }

    /** 清单注释。所有修改都是整行地加减，不动用户写的其他内容 */
    private class Header(private val text: String, private val end: Int) {
        private val content = text.substring(0, end)

        fun tags(): List<Pair<String, Int>> = TAG.findAll(content).map { match ->
            val group = checkNotNull(match.groups[1])
            group.value to group.range.first
        }.toList()

        fun lineAt(offset: Int): Int = lineAt(text, offset)

        fun lineOf(tag: String): Int = content.indexOf(tag).let { if (it < 0) 1 else lineAt(it) }

        fun lineOf(error: ManifestException): Int = when (error.problem) {
            ManifestProblem.InvalidId -> lineOf("@id").takeIf { it > 1 } ?: lineOf("@neri")
            ManifestProblem.UnknownPermission -> lineOf("@permission ${error.detail}")
            ManifestProblem.InvalidHost -> lineOf(error.detail.takeIf { it != ModPermission.Network.id } ?: "@permission network")
            ManifestProblem.InvalidSetting -> lineOf("\"${error.detail}\"").takeIf { it > 1 } ?: lineOf("@setting")
            ManifestProblem.InvalidUpdateUrl -> lineOf("@update")
            else -> lineOf("@neri")
        }

        /** 加在最后一条权限后面，没有权限时加在清单末尾 */
        fun add(line: String): ScriptEdit? {
            val last = content.lastIndexOf("@permission")
            val at = if (last >= 0) content.indexOf('\n', last) else content.lastIndexOf('\n')
            return if (at < 0) null else ScriptEdit(at, at, "\n * $line")
        }

        fun append(tag: String, value: String): ScriptEdit? {
            val start = NETWORK.find(content)?.range?.first ?: return null
            val at = content.indexOf('\n', start + tag.length - 1).let { if (it < 0) return null else it }
            return ScriptEdit(at, at, " $value")
        }

        fun remove(tag: String): ScriptEdit? {
            val at = Regex(Regex.escape(tag) + """(?=\s)""").find(content)?.range?.first ?: return null
            val start = content.lastIndexOf('\n', at)
            val stop = content.indexOf('\n', at)
            return if (start < 0 || stop < 0) null else ScriptEdit(start, stop, "")
        }

        private companion object {
            val TAG = Regex("""^\s*(?:/\*+|\*)?\s*@([\w.:-]+)""", RegexOption.MULTILINE)
            val NETWORK = Regex("""@permission\s+network(?=\s)""")
        }
    }
}

/** 名单里不写端口时只允许默认端口，代码里写了别的端口就不算覆盖 */
private fun NetworkRule.covers(address: String): Boolean {
    val host = address.substringBefore(':')
    val port = address.substringAfter(':', "").toIntOrNull()
    return matchesEverything || if (port == null) matches(host, 443) || matches(host, 80) else ':' in pattern && matches(host, port)
}

internal fun lineAt(text: String, offset: Int): Int {
    var line = 1
    for (index in 0 until offset.coerceAtMost(text.length)) if (text[index] == '\n') line++
    return line
}

/** 差一两个字母的多半是拼错了，差得更多就不猜 */
internal fun nearest(word: String, options: List<String>): String? = options
    .map { it to distance(word.lowercase(), it.lowercase()) }
    .filter { (option, distance) -> distance <= if (option.length > 4) 2 else 1 }
    .minByOrNull { it.second }?.first

private fun distance(first: String, second: String): Int {
    var row = IntArray(second.length + 1) { it }
    for (i in 1..first.length) {
        val next = IntArray(second.length + 1)
        next[0] = i
        for (j in 1..second.length) {
            val replace = row[j - 1] + if (first[i - 1] == second[j - 1]) 0 else 1
            next[j] = minOf(replace, row[j] + 1, next[j - 1] + 1)
        }
        row = next
    }
    return row[second.length]
}
