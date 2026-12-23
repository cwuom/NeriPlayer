package moe.ouom.neriplayer.mod.authoring

import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.CodeBlocks
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk

/**
 * 要让 AI 做的事，以及它需要知道的现状
 *
 * 单个脚本放在 [source] 里。几个文件的模组用 [files]，是路径和内容；没有给出内容的文件只在 [others] 里写名字，例如图片
 */
class AssistantTask(
    val goal: String, val source: String = "", val problems: List<String> = emptyList(), val logs: List<String> = emptyList(),
    val files: Map<String, String> = emptyMap(), val others: List<String> = emptyList()
)

/**
 * 教 AI 写模组的说明
 *
 * 先讲模组怎样运行，再给规则、步骤、常见错误和自查清单，最后是接口的说明和类型声明原文，
 * 这样 AI 不需要联网查，也不容易编出不存在的接口。[notes] 是 `assistant` 目录里对应语言的那一份
 */
class AssistantPrompt(private val api: ScriptApi, private val declarations: String, private val manual: ApiManual, notes: String) {
    private val chinese: Boolean = manual.chinese
    private val sections: Map<String, String> = SECTION.split(notes).drop(1).map(String::trim)
        .let { texts -> SECTION.findAll(notes).map { it.groupValues[1] }.zip(texts.asSequence()).toMap() }

    /** 给连上 MCP 的 AI 看，它能自己检查和试运行 */
    fun reference(): String =
        (sections("how", "files", "tools", "rules", "mistakes", "check") + permissions() + limits() + types()).joinToString("\n\n")

    /** 复制给只能聊天的 AI，要用到的资料一次给全 */
    fun build(task: AssistantTask, example: String): String = buildList {
        add(pick("你来帮我写一个 NeriPlayer 音乐播放器的模组。", "Help me write a mod for the music player NeriPlayer."))
        add(pick("## 要做的事\n", "## Task\n") + task.goal.ifBlank { pick("先看懂下面的代码，等我说明要改什么。", "Read the code below and wait for my request.") })
        addAll(sections("chat", "how", "files", "rules", "mistakes"))
        add(permissions())
        add(limits())
        add(types())
        val related = manual.related(task.goal, MAX_EXAMPLES).filter { it.isCode }
        if (related.isNotEmpty()) add(pick("## 可能用得上的接口\n", "## APIs you may need\n") + related.joinToString("\n\n") { manual.describe(it) })
        val current = current(task)
        if (current.isEmpty()) add(pick("## 可以参考的写法\n", "## A working example\n") + code(example))
        else add(pick("## 现在的代码\n", "## Current code\n") + current)
        if (task.problems.isNotEmpty()) add(pick("## 编辑器查出的问题\n", "## Problems found by the editor\n") + bullets(task.problems))
        if (task.logs.isNotEmpty()) add(pick("## 最近的日志\n", "## Recent log\n") + code(task.logs.joinToString("\n"), ""))
        addAll(sections("check", "answer"))
    }.joinToString("\n\n")

    private fun current(task: AssistantTask): String {
        if (task.files.isEmpty()) return if (task.source.isBlank()) "" else code(task.source)
        val blocks = task.files.map { (path, text) -> CodeBlocks.block(path, text) }
        val rest = if (task.others.isEmpty()) emptyList()
        else listOf(pick("包里还有这些文件，需要看内容就告诉我：\n", "The package also has these files. Tell me if you need to see one:\n") + bullets(task.others.map { "`$it`" }))
        return (blocks + rest).joinToString("\n\n")
    }

    private fun sections(vararg names: String): List<String> = names.map(sections::getValue)

    private fun permissions(): String = pick("## 权限\n", "## Permissions\n") +
        api.permissions().joinToString("\n") { "- `${it.name}` ${it.about(chinese)}${risk(it.name)}" }

    private fun risk(id: String): String = when (ModPermission.find(id)?.risk) {
        ModPermissionRisk.High -> pick("（高风险，确实需要才写）", " (high risk, only when really needed)")
        else -> ""
    }

    /** 类型声明里看不出来的内容：什么时候运行、在哪里生效、有什么限制 */
    private fun limits(): String = pick("## 接口的行为和限制\n", "## Behaviour and limits of the API\n") + manual.topics
        .filter { it.more.isNotEmpty() && it.group != ApiManual.LX && !it.name.startsWith("@") }
        .joinToString("\n") { "- `${it.title}` ${it.about}${pick("。", ". ")}${it.more}" }

    private fun types(): String = pick("## 接口\n", "## API\n") + code(declarations.trim(), "ts")

    private fun pick(zh: String, en: String): String = if (chinese) zh else en

    private fun bullets(lines: List<String>): String = lines.joinToString("\n") { "- $it" }

    private fun code(text: String, language: String = "js"): String = "```$language\n${text.trim()}\n```"

    private companion object {
        val SECTION = Regex("""<!-- (\w+) -->""")
        const val MAX_EXAMPLES = 4
    }
}

/** 从 AI 的回答里取出代码。有好几段时取最长的，一段都没有时看整段内容是不是脚本 */
fun extractScript(answer: String): String? {
    val blocks = CODE_BLOCK.findAll(answer).map { it.groupValues[1] }.filter(::isScript).toList()
    return (blocks.maxByOrNull(String::length) ?: answer.takeIf(::isScript))?.trim()?.plus("\n")
}

private fun isScript(text: String): Boolean = text.trimStart().startsWith("/*") && "*/" in text

private val CODE_BLOCK = Regex("""```[A-Za-z]*(?:[ \t]+mod\.js)?[ \t]*\r?\n(.*?)\r?\n[ \t]*```""", RegexOption.DOT_MATCHES_ALL)

/** 报错里第一个落在模组脚本里的行号，应用自己的脚本不算 */
fun scriptLine(failure: String): Int? = ScriptPosition.find(failure)?.line
