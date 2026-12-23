package moe.ouom.neriplayer.mod.authoring.script

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 接口清单里的一条：接口、对象里的一项，或者一个可以选的词
 *
 * [insert] 里的 `$0` 是补全以后光标的位置。[args] 依次说明每个参数要填什么：以 `#` 开头是词表，
 * 以 `@` 开头是回调，其余是对象的名字。写了词表又写了 [shape] 时，两种写法都可以
 */
@Serializable
class ApiEntry(
    val name: String,
    val call: String? = null,
    val insert: String? = null,
    val args: List<String> = emptyList(),
    val returns: String? = null,
    val needs: String? = null,
    val shape: String? = null,
    val values: List<String> = emptyList(),
    val words: String? = null,
    val input: String? = null,
    private val zh: String = "",
    private val en: String = ""
) {
    fun about(chinese: Boolean): String = if (chinese) zh else en
}

/** 一种对象的写法。[variables] 是习惯上用来装它的变量名，[element] 是它写成数组时每一项的写法 */
@Serializable
class ApiShape(val members: List<ApiEntry>, val variables: List<String> = emptyList(), val element: String? = null)

@Serializable
private class ApiFile(
    val calls: List<ApiEntry>,
    val shapes: Map<String, ApiShape>,
    val words: Map<String, List<ApiEntry>>,
    val tags: List<ApiEntry>,
    val settings: List<ApiEntry>,
    val snippets: List<ApiEntry>
)

/** 模组能用的全部接口。补全、查错、接口说明和给 AI 的提示词都读这一份 */
class ScriptApi private constructor(file: ApiFile) {
    val calls: List<ApiEntry> = file.calls
    val snippets: List<ApiEntry> = file.snippets
    val tags: List<ApiEntry> = file.tags
    val settings: List<ApiEntry> = file.settings
    private val shapes = file.shapes
    private val words = file.words
    private val byName = file.calls.associateBy(ApiEntry::name)
    private val byOwner = file.calls.groupBy { it.name.substringBeforeLast('.', "") }
    private val byVariable = file.shapes.flatMap { (name, shape) -> shape.variables.map { it to name } }.toMap()

    /** 不带点的名字，写代码时从这里起头 */
    val roots: List<String> = file.calls.map { it.name.substringBefore('.') }.distinct()

    fun find(path: String): ApiEntry? = byName[path]

    /** [owner] 后面打一个点以后能接的内容 */
    fun membersOf(owner: String): List<ApiEntry> = byOwner[owner].orEmpty()

    fun shape(name: String?): ApiShape? = name?.let { shapes[it.removeSuffix(LIST)] }

    fun shapeNames(): Set<String> = shapes.keys

    fun shapeOfVariable(name: String): String? = byVariable[name]

    fun words(list: String?): List<ApiEntry> = list?.let(words::get).orEmpty()

    fun wordLists(): Set<String> = words.keys

    fun permissions(): List<ApiEntry> = words(PERMISSIONS)

    /** 需要 [permission] 的接口和对象项，只取最后一段名字 */
    fun namesNeeding(permission: String): List<String> = (calls + shapes.values.flatMap(ApiShape::members))
        .filter { it.needs == permission }.map { it.name.substringAfterLast('.') }

    /** 数组写法里每一项的样子，不是数组时为空 */
    fun elementOf(shape: String?): String? = when {
        shape == null -> null
        shape.endsWith(LIST) -> shape.removeSuffix(LIST)
        else -> shapes[shape]?.element
    }

    companion object {
        const val PERMISSIONS = "#permissions"
        const val SETTINGS = "#settings"

        /** 包里的文件，和 i18n 里写过的文字。每个模组不一样，不在这份清单里 */
        const val FILES = "#files"
        const val TEXTS = "#texts"
        const val LIST = "[]"
        private val json = Json { ignoreUnknownKeys = false }

        fun parse(text: String): ScriptApi = ScriptApi(json.decodeFromString<ApiFile>(text))
    }
}
