package moe.ouom.neriplayer.mod.authoring.manual

import kotlin.math.ln
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.authoring.script.ApiEntry
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/**
 * 接口说明里的一条：一个接口、一个钩子或事件、清单里的一行，或者一项权限
 *
 * [name] 是说明里的唯一名字，清单里的内容以 `@` 开头。[more] 讲在哪里生效、有什么限制，[code] 是能运行的例子
 */
class ApiTopic internal constructor(
    val name: String,
    val group: String,
    val entry: ApiEntry,
    val about: String,
    val more: String,
    val code: String,
    internal val run: Boolean,
    internal val header: List<String>,
    /** 例子要用的文件，和代码放在同一个包里 */
    val files: Map<String, String> = emptyMap()
) {
    /** 界面上显示的写法，接口带上参数 */
    val title: String get() = if (name.startsWith(TAG)) name.substringAfter(' ') else entry.name + entry.call.orEmpty()

    /** 例子能不能装上运行。洛雪脚本和清单的写法只能看 */
    val runnable: Boolean get() = isCode && group != ApiManual.LX

    /** 例子是代码，清单的写法不是 */
    val isCode: Boolean get() = code.isNotEmpty() && group != HEADER
}

/** 按想做的事分的一类。[about] 说明这一类能做什么 */
class ApiGroup internal constructor(val name: String, val title: String, val about: String, val topics: List<ApiTopic>)

enum class ApiRole { Takes, Returns, Contains, Choices, NeededBy }

/** 一条说明下面的内容，例如某个参数里能写的字段。[name] 是参数名，没有时为空 */
class ApiPart internal constructor(val role: ApiRole, val name: String, val entries: List<ApiEntry>)

/** 全部接口和每个接口下面能做什么。软件里的接口大全、编辑器的侧栏和 AI 工具读的都是这一份 */
class ApiManual(private val desk: ScriptDesk, text: String, val chinese: Boolean) {
    private val api: ScriptApi = desk.api
    val groups: List<ApiGroup> = Json.decodeFromString<ManualFile>(text).groups.map(::group)
    val topics: List<ApiTopic> = groups.flatMap(ApiGroup::topics)
    private val texts: Map<ApiTopic, String> by lazy { topics.associateWith { describe(it) } }

    fun find(name: String): ApiTopic? = topics.firstOrNull { it.name == name }

    /** 名字对得上的排前面，其次是说明，最后是藏在参数里的字段。几个词要同时满足 */
    fun search(query: String): List<ApiTopic> {
        val words = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        return topics.mapNotNull { topic -> words.map { rank(topic, it) ?: return@mapNotNull null }.sum() to topic }
            .sortedBy { it.first }.map { it.second }
    }

    private fun rank(topic: ApiTopic, word: String): Int? {
        fun String.has() = contains(word, ignoreCase = true)
        val last = topic.name.substringAfterLast('.')
        return when {
            last.equals(word, ignoreCase = true) -> 0
            last.startsWith(word, ignoreCase = true) -> 1
            topic.name.has() -> 2
            topic.about.has() -> 3
            topic.more.has() -> 4
            texts.getValue(topic).has() -> 5
            else -> null
        }
    }

    /** 和一句话最有关系的几条。中文不分词，按相邻两个字来比，越少见的词分量越重 */
    fun related(goal: String, limit: Int): List<ApiTopic> {
        val candidates = topics.filter { it.runnable && !it.name.startsWith(TAG) }
        val texts = candidates.associateWith { listOf(it.name, it.about, it.more, it.code).joinToString("\n").lowercase() }
        val words = WORD.findAll(goal.lowercase()).flatMap { match ->
            if (match.value[0].code < FIRST_WIDE) listOf(match.value) else match.value.windowed(2)
        }.toSet()
        val scores = LinkedHashMap<ApiTopic, Double>()
        for (word in words) {
            val found = candidates.filter { word in texts.getValue(it) }
            // 哪里都有的词说明不了什么
            if (found.size > candidates.size / COMMON) continue
            found.forEach { scores.merge(it, ln(candidates.size / found.size.toDouble()) * if (word in it.about.lowercase()) 2 else 1, Double::plus) }
        }
        // 分数一样时说明越短的越专一。先后要固定，同一句话每次得到的才一样
        return scores.entries.filter { it.value >= MIN_SCORE }
            .sortedWith(compareByDescending<Map.Entry<ApiTopic, Double>> { it.value }.thenBy { it.key.about.length }).take(limit).map { it.key }
    }

    /** 点开一条以后看到的内容。字段自己也可以再点开，所以只给一层，对象互相包含时也不会没完没了 */
    fun parts(entry: ApiEntry): List<ApiPart> = buildList {
        val names = parameters(entry)
        entry.args.forEachIndexed { index, shape -> addPart(ApiRole.Takes, names.getOrElse(index) { "" }, members(shape)) }
        addPart(ApiRole.Takes, "", members(entry.input))
        addPart(ApiRole.Contains, "", members(entry.shape))
        addPart(ApiRole.Choices, "", api.words(entry.words))
        addPart(ApiRole.Choices, "", entry.values.map { ApiEntry(it) })
        addPart(ApiRole.Returns, "", members(entry.returns))
    }

    /** 分类卡片上列出来的名字。音源这种一个接口里有好几个函数的，把函数也列上 */
    fun names(topic: ApiTopic): List<String> {
        val own = topic.name.substringAfter(' ').let { if (topic.entry.call == null || !OWNERS.any(it::startsWith)) it else it.substringAfterLast('.') }
        return listOf(own) + topic.entry.args.flatMap { shape -> members(shape).filter { it.call != null && it.name.startsWith("on").not() }.map(ApiEntry::name) }
    }

    /** 需要这项权限的接口、钩子和事件 */
    fun neededBy(permission: String): List<ApiTopic> = topics.filter { it.entry.needs == permission }

    fun parts(topic: ApiTopic): List<ApiPart> = parts(topic.entry) + if (topic.group != PERMISSIONS) emptyList() else buildList {
        addPart(ApiRole.NeededBy, "", neededBy(topic.entry.name).map(ApiTopic::entry))
    }

    private fun MutableList<ApiPart>.addPart(role: ApiRole, name: String, entries: List<ApiEntry>) {
        if (entries.isNotEmpty()) add(ApiPart(role, name, entries))
    }

    private fun members(shape: String?): List<ApiEntry> = when {
        shape == null -> emptyList()
        shape.startsWith("#") -> api.words(shape)
        else -> api.shape(shape)?.members.orEmpty()
    }

    private fun parameters(entry: ApiEntry): List<String> =
        entry.call.orEmpty().removeSurrounding("(", ")").split(',').map { it.trim().removeSuffix("?") }

    /** 能直接安装的完整模组，已经写好需要的权限。只能看不能运行的返回 null */
    fun build(topic: ApiTopic, id: String): ModPackage? {
        if (!topic.runnable) return null
        return topic.files.entries.fold(ModPackage.ofScript(script(topic, id))) { all, (path, text) -> all.with(path, text) }
    }

    private fun script(topic: ApiTopic, id: String): String {
        val button = if (topic.run) listOf("""setting {"key":"run","type":"button","title":"${pick("运行", "Run")}"}""") else emptyList()
        val tags = listOf("neri ${ModManifestParser.API_LEVEL}", "id $id", "name ${topic.entry.name}", "version 1.0.0") + topic.header + button
        val body = if (topic.run) "neri.settings.onClick('run', async () => {\n${topic.code.prependIndent("  ")}\n})" else topic.code
        return withPermissions((listOf("/**") + tags.map { " * @$it" } + " */").joinToString("\n") + "\n\n$body\n")
    }

    /** 编辑器查得出缺哪些权限和主机，照着它给的改法补齐 */
    private fun withPermissions(source: String): String {
        var text = source
        repeat(MAX_FIXES) {
            val missing = desk.review(desk.glance(text)).problems
                .firstOrNull { it.kind == ScriptProblemKind.MissingPermission || it.kind == ScriptProblemKind.MissingHost }
            val fix = missing?.fix ?: return text
            text = text.replaceRange(fix.from, fix.to, fix.text)
        }
        return text
    }

    /** 给 AI 看的文字版，字段一层层展开，同一种对象只写一次 */
    fun describe(topic: ApiTopic, code: String = topic.code): String = buildString {
        appendLine(topic.title + topic.entry.needs?.let { "  (@permission $it)" }.orEmpty())
        listOf(topic.about, topic.more).filter(String::isNotEmpty).forEach(::appendLine)
        describe(parts(topic), "", HashSet())
        if (code.isNotEmpty()) appendLine("${pick("例子", "Example")}:\n" + if (topic.files.isEmpty()) "```js\n${code.trim()}\n```" else CodeBlocks.block(PackPaths.ENTRY, code))
        topic.files.forEach { (path, text) -> appendLine(CodeBlocks.block(path, text)) }
    }.trimEnd()

    private fun StringBuilder.describe(parts: List<ApiPart>, indent: String, seen: MutableSet<List<ApiEntry>>) {
        for (part in parts) {
            appendLine("$indent${listOf(roleName(part.role), part.name).filter(String::isNotEmpty).joinToString(" ")}:")
            // 值太多又没有说明的，写在一行里
            if (part.entries.all { it.about(chinese).isEmpty() }) appendLine("$indent  " + part.entries.joinToString(", ", transform = ApiEntry::name))
            else if (!seen.add(part.entries)) appendLine("$indent  ${pick("同上", "as above")}")
            else part.entries.forEach { entry ->
                val needs = entry.needs?.let { " (@permission $it)" }.orEmpty()
                appendLine("$indent  ${entry.name}${entry.call.orEmpty()}$needs: ${entry.about(chinese)}")
                if (part.role != ApiRole.NeededBy) describe(parts(entry), "$indent    ", seen)
            }
        }
    }

    private fun roleName(role: ApiRole): String = when (role) {
        ApiRole.Takes -> pick("参数", "Takes")
        ApiRole.Returns -> pick("返回", "Returns")
        ApiRole.Contains -> pick("内容", "Contains")
        ApiRole.Choices -> pick("可以是", "One of")
        ApiRole.NeededBy -> pick("用到它的接口", "Needed by")
    }

    private fun group(file: ManualFile.Group): ApiGroup =
        ApiGroup(file.name, localized(file.title), localized(file.about), file.topics.map { topic(file.name, it) })

    private fun topic(group: String, file: ManualFile.Topic): ApiTopic {
        val entry = checkNotNull(entryOf(file.name)) { "unknown topic ${file.name}" }
        return ApiTopic(
            file.name, group, entry, entry.about(chinese), localized(file.more), localized(file.code), file.run, file.header.map(::localized),
            file.files.mapValues { localized(it.value) }
        )
    }

    private fun entryOf(name: String): ApiEntry? {
        if (!name.startsWith(TAG)) return api.find(name) ?: (api.words(EVENTS) + api.words(HOOKS)).firstOrNull { it.name == name }
        val last = name.substringAfter(' ').removePrefix(TAG)
        return when {
            name.startsWith("@permission ") -> api.permissions()
            name.startsWith("@setting ") -> api.settings
            else -> api.tags
        }.firstOrNull { it.name == last }
    }

    private fun localized(text: String): String = text.replace(BILINGUAL) { it.groupValues[if (chinese) 1 else 2] }

    private fun pick(zh: String, en: String): String = if (chinese) zh else en

    @Serializable
    private class ManualFile(val groups: List<Group>) {
        @Serializable
        class Group(val name: String, val title: String, val about: String, val topics: List<Topic>)

        /** [run] 的例子要等用户点了按钮才能运行，[header] 是清单里另外要写的内容，[files] 是包里别的文件 */
        @Serializable
        class Topic(
            val name: String, val more: String = "", val code: String = "", val run: Boolean = false, val header: List<String> = emptyList(),
            val files: Map<String, String> = emptyMap()
        )
    }

    companion object {
        const val LX = "lx"
        private const val PERMISSIONS = "permissions"
        private const val EVENTS = "#events"
        private const val HOOKS = "#hooks"
        private const val MAX_FIXES = 8
        private val OWNERS = listOf("neri.", "lx.")

        /** 汉字写成编码范围，Android 9 的正则不认识 `\p{IsHan}`，一加载这个类就会崩溃 */
        private val WORD = Regex("""[a-z][a-z.]{2,}|[\u3400-\u4dbf\u4e00-\u9fff]{2,}""")
        private const val FIRST_WIDE = 0x3000
        private const val COMMON = 4
        private const val MIN_SCORE = 3.0
        private val BILINGUAL = Regex("""\{\{(.*?)\|(.*?)\}\}""")
    }
}

private const val TAG = "@"
private const val HEADER = "header"
