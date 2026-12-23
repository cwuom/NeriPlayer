package moe.ouom.neriplayer.mod.authoring

import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule

enum class ScriptProblemKind(val severity: Severity) {
    WidePunctuation(Severity.Error),
    Syntax(Severity.Error),
    Manifest(Severity.Error),
    UnknownCall(Severity.Error),
    MissingPermission(Severity.Warning),
    MissingHost(Severity.Warning),
    UndeclaredSetting(Severity.Warning),
    UnknownTag(Severity.Warning),
    UnusedPermission(Severity.Hint);

    enum class Severity { Error, Warning, Hint }
}

/** 把 [from] 到 [to] 换成 [text] */
class ScriptEdit(val from: Int, val to: Int, val text: String)

/** [line] 从 1 开始。[fix] 不为空时可以一键改好 */
class ScriptProblem(
    val kind: ScriptProblemKind,
    val detail: String,
    val line: Int,
    val fix: ScriptEdit? = null,
    val manifest: ManifestException? = null
)

/** 不运行代码就能看出来的问题：清单写错、少要了权限、主机没写进名单、接口名字拼错 */
class ScriptInspector(private val api: ScriptApi, private val language: String = "") {
    fun inspect(text: String, reading: ScriptReading): List<ScriptProblem> = widePunctuation(text, reading) + parts(text, reading)

    /** 从网页或聊天里粘贴来的代码经常带着中文标点，一次全部换掉 */
    private fun widePunctuation(text: String, reading: ScriptReading): List<ScriptProblem> {
        val fix = WidePunctuation.fix(text, reading.tokens) ?: return emptyList()
        return listOf(ScriptProblem(ScriptProblemKind.WidePunctuation, text[fix.from].toString(), lineAt(text, fix.from), fix))
    }

    private fun parts(text: String, reading: ScriptReading): List<ScriptProblem> {
        val header = Header(text, reading.headerEnd)
        val manifest = try {
            ModManifestParser.parse(text, language)
        } catch (error: ManifestException) {
            return listOf(ScriptProblem(ScriptProblemKind.Manifest, error.detail, header.lineOf(error), manifest = error)) + typos(header)
        }
        // 洛雪脚本没有权限声明，接口也不归这里管
        if (manifest.kind != ModKind.Neri) return emptyList()
        return (typos(header) + unknownCalls(text, reading) + permissions(text, reading, header, manifest) + hosts(text, reading, header, manifest) +
            settings(text, reading, header) + unused(reading, header, manifest)).sortedBy { it.kind.severity }
    }

    private fun unknownCalls(text: String, reading: ScriptReading) = reading.unknown.map { mention ->
        val owner = text.substring(0, mention.offset).trimEnd('.', '?').takeLastWhile { it.isLetterOrDigit() || it == '.' }
        val nearest = nearest(mention.name, api.membersOf(owner).map { it.name.substringAfterLast('.') })
        ScriptProblem(
            ScriptProblemKind.UnknownCall, "$owner.${mention.name}", lineAt(text, mention.offset),
            nearest?.let { ScriptEdit(mention.offset, mention.offset + mention.name.length, it) }
        )
    }

    private fun permissions(text: String, reading: ScriptReading, header: Header, manifest: ModManifest) =
        reading.needs
            // 工具函数写了但没有人调用，里面的内容不会执行
            .filter { it.name !in manifest.permissions && reading.names[it.owner] != 1 }
            .distinctBy(ScriptMention::name)
            .map { need ->
                val hosts = if (need.name == ModPermission.Network.id) reading.hosts.map(ScriptMention::name).distinct() else emptyList()
                val line = (listOf("@permission", need.name) + hosts).joinToString(" ")
                ScriptProblem(ScriptProblemKind.MissingPermission, need.name, lineAt(text, need.offset), header.add(line))
            }

    private fun hosts(text: String, reading: ScriptReading, header: Header, manifest: ModManifest): List<ScriptProblem> {
        if (ModPermission.Network.id !in manifest.permissions) return emptyList()
        val rules = manifest.networkHosts.mapNotNull(NetworkRule::parse)
        return reading.hosts.distinctBy(ScriptMention::name).filterNot { mention -> rules.any { it.covers(mention.name) } }.map { mention ->
            ScriptProblem(ScriptProblemKind.MissingHost, mention.name, lineAt(text, mention.offset), header.append("@permission network", mention.name))
        }
    }

    private fun settings(text: String, reading: ScriptReading, header: Header) = reading.calls
        .filter { (it.path == "neri.settings.get" || it.path == "neri.settings.request") && it.first != null && it.first !in reading.settingKeys }
        .distinctBy(ScriptCall::first)
        .map { call ->
            val declaration = """@setting {"key":"${call.first}","type":"switch","title":"${call.first}","default":true}"""
            ScriptProblem(ScriptProblemKind.UndeclaredSetting, call.first.orEmpty(), lineAt(text, call.offset), header.add(declaration))
        }

    /** 只看名字有没有出现过：换个变量名来调用也算用到，宁可漏报 */
    private fun unused(reading: ScriptReading, header: Header, manifest: ModManifest): List<ScriptProblem> {
        // 刚写好清单、代码还没开始写
        if (reading.calls.isEmpty()) return emptyList()
        val used = reading.needs.mapTo(HashSet(), ScriptMention::name)
        // 音源和钩子只给出播放地址时不用自己请求，主机照样要在名单里
        if (reading.hosts.isNotEmpty()) used += ModPermission.Network.id
        return manifest.permissions.filterNot { it in used || it == ModPermission.LocalNetwork.id || mentions(reading, it) }.map { id ->
            ScriptProblem(ScriptProblemKind.UnusedPermission, id, header.lineOf("@permission $id"), header.remove("@permission $id"))
        }
    }

    private fun mentions(reading: ScriptReading, permission: String): Boolean =
        api.namesNeeding(permission).any { it in reading.names || it in reading.properties }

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
