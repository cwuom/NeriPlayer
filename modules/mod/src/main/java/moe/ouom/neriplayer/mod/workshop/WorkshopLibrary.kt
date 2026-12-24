package moe.ouom.neriplayer.mod.workshop

import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModIdentity
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.SvgException
import moe.ouom.neriplayer.mod.authoring.icon.SvgIcon
import moe.ouom.neriplayer.mod.authoring.icon.SvgProblem
import moe.ouom.neriplayer.mod.authoring.manual.ApiGroup
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.mod.authoring.manual.CodeBlocks

/** 一份随时能读的资料，[read] 到真正要看时才去读 */
class WorkshopDocument internal constructor(
    val uri: String, val name: String, val about: String, val mimeType: String, val read: () -> String
)

/** 给 AI 看的说明、例子和图标。每一份都在用到时才读，用完不留在内存里 */
class WorkshopLibrary internal constructor(private val authoring: ModAuthoring) {
    /** 说明用英文给，搜索时中文也认 */
    private fun manual(): ApiManual = authoring.manual(chinese = false)

    fun guide(): String = authoring.prompt().reference()

    fun example(key: String): String {
        if (key !in EXAMPLES) throw WorkshopRefusal("There is no example \"$key\". Available: ${EXAMPLES.joinToString()}.")
        return CodeBlocks.of(authoring.starter(key).build(ModIdentity(EXAMPLE_ID, key)))
    }

    // ---------- 接口 ----------

    fun overview(): String = manual().groups.joinToString("\n\n") { group ->
        "## ${group.name}: ${group.title}\n${group.about}\n${group.topics.joinToString(", ") { it.name }}"
    }

    fun api(query: String): String {
        val manual = manual()
        manual.groups.firstOrNull { it.name == query }?.let { return whole(manual, it) }
        exact(manual, query)?.let { return complete(manual, it) }
        val names = both { it.search(query) }.ifEmpty { both { it.related(query, MAX_FULL) } }
        val found = names.mapNotNull(manual::find)
        return when {
            found.isEmpty() -> throw WorkshopRefusal(
                "Nothing in the API matches \"$query\". Call mod_api without a query for all names. " +
                    "If there is really nothing, the app cannot do it: tell the user instead of inventing a call."
            )
            found.size <= MAX_FULL -> found.joinToString("\n\n---\n\n") { complete(manual, it) }
            else -> found.take(MAX_FOUND).joinToString("\n") { "- ${it.name}: ${it.about}" } + "\n\nCall mod_api with one of these names for the details."
        }
    }

    /** 问的可能是中文也可能是英文，两份说明都找一遍 */
    private fun both(find: (ApiManual) -> List<ApiTopic>): List<String> =
        listOf(false, true).flatMap { find(authoring.manual(chinese = it)) }.map(ApiTopic::name).distinct()

    /** `storage.get`、`get` 这样只写了后半截的名字，只对得上一个时也算 */
    private fun exact(manual: ApiManual, query: String): ApiTopic? =
        manual.find(query) ?: manual.topics.filter { it.name.endsWith(".$query") }.singleOrNull()

    /** 例子换成能直接安装的整个文件，清单怎么写也就看到了 */
    private fun complete(manual: ApiManual, topic: ApiTopic): String =
        manual.describe(topic, manual.build(topic, EXAMPLE_ID)?.script ?: topic.code)

    private fun whole(manual: ApiManual, group: ApiGroup): String =
        "# ${group.title}\n${group.about}\n\n" + group.topics.joinToString("\n\n---\n\n", transform = manual::describe)

    // ---------- 图标 ----------

    fun icons(query: String): List<ModGlyph> = authoring.glyphs().filter { it.matches(query) }

    fun icon(key: String): Pair<ModIconChoice, String> {
        val glyph = authoring.glyphs().firstOrNull { it.key == key }
            ?: throw WorkshopRefusal("There is no icon \"$key\". Search for one with query.")
        return ModIconChoice(glyph) to glyph.solid
    }

    fun drawn(svg: String): Pair<ModIconChoice, String> = try {
        val icon = SvgIcon.read(svg)
        ModIconChoice(icon.shapes) to icon.manifestText
    } catch (error: SvgException) {
        throw WorkshopRefusal(
            when (error.problem) {
                SvgProblem.NotAnIcon -> "This is neither SVG markup nor a path."
                SvgProblem.Unsupported -> "Only plain shapes work: no gradients, pictures, text or transforms. Flatten the drawing first."
                SvgProblem.TooDetailed -> "The drawing is too detailed for an icon. Use fewer points."
            }
        )
    }

    // ---------- 资料 ----------

    fun documents(): List<WorkshopDocument> = listOf(
        WorkshopDocument("${ROOT}guide", "How to write a mod", "How mods run, the steps, rules, common mistakes and types", MARKDOWN, ::guide),
        WorkshopDocument("${ROOT}neri-mod.d.ts", "neri-mod.d.ts", "Type declarations of the whole API", "application/typescript", authoring::declarations),
        WorkshopDocument("${ROOT}api", "API overview", "Every group of the API and the names in it", MARKDOWN, ::overview)
    ) + manual().groups.map { group ->
        WorkshopDocument("${ROOT}api/${group.name}", "API: ${group.title}", group.about, MARKDOWN) { api(group.name) }
    } + EXAMPLES.map { key ->
        WorkshopDocument("${ROOT}examples/$key", "Example: $key", "A complete mod that runs, every file with its path", MARKDOWN) { example(key) }
    }

    fun document(uri: String): WorkshopDocument? = documents().firstOrNull { it.uri == uri }

    internal companion object {
        /** 洛雪脚本没有权限声明，不让 AI 装 */
        val EXAMPLES = ModStarter.KEYS - "lx"
        private const val ROOT = "neri-mod://"
        private const val MARKDOWN = "text/markdown"
        private const val EXAMPLE_ID = "my.example"
        private const val MAX_FULL = 2
        private const val MAX_FOUND = 30
    }
}
