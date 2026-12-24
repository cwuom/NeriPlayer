package moe.ouom.neriplayer.mod.manifest

import java.security.MessageDigest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

enum class ManifestProblem {
    MissingHeader,
    MissingName,
    InvalidId,
    UnsupportedApi,
    UnknownPermission,
    InvalidHost,
    InvalidSetting,
    InvalidUpdateUrl,
    TooLarge,

    /** 包里的文件太多，或者解开以后太大 */
    PackageTooLarge,

    /** 不是 ZIP，或者解不开 */
    InvalidArchive,

    /** 包里没有 mod.js */
    MissingEntry,

    /** 文件名或路径不能用，[ManifestException.detail] 是哪一个和为什么 */
    InvalidPath,

    /** i18n 里的文件写错了 */
    InvalidWords
}

class ManifestException(val problem: ManifestProblem, val detail: String = "") :
    IllegalArgumentException("$problem: $detail")

/**
 * 读脚本开头的注释块。写了 `@neri` 的按 NeriPlayer 模组解析，否则按洛雪自定义源解析
 *
 * 清单和代码在同一个文件里，用户核对过的权限不会和实际运行的代码分家
 */
object ModManifestParser {
    const val API_LEVEL = 1
    const val MAX_SCRIPT_CHARS = 2 * 1024 * 1024
    private const val MAX_FIELD_CHARS = 256
    private const val MAX_LX_NAME_CHARS = 24
    private const val MAX_ICON_CHARS = 4096
    private const val MAX_SETTINGS = 64
    private const val LX_ID_CHARS = 16
    private const val LX_DEFAULT_NAME = "user_api_"
    private const val LX_DEFAULT_NAME_CHARS = 6

    private val tag = Regex("""^\s*\*?\s*@([\w.:-]+)(?:\s+(.*?))?\s*$""")
    private val identifier = Regex("[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")
    private val settingKey = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
    private val json = Json { ignoreUnknownKeys = true }

    /** 每个模组一个目录，应用自己记东西的这些文件和它们放在一起，名字不能撞上 */
    private val ownFiles = setOf("index.json", "index.broken.json", "effects.json", "tasks.json", "running.json", "suspects.json", "bundle.txt")

    fun isValidId(id: String): Boolean = id.length <= ID_CHARS && identifier.matches(id) && id !in ownFiles

    /**
     * [language] 是界面语言标签，`@name:en` 这类带语言的标签优先于不带的。
     * [knownName] 是已经装好的模组现在的名字，没写名字的洛雪脚本改动后仍然认作同一个。
     * [words] 是包里 `i18n` 的文字，清单里写成 `%键%` 就取它
     */
    fun parse(script: String, language: String = "", knownName: String = "", words: Map<String, String> = emptyMap()): ModManifest {
        if (script.length > MAX_SCRIPT_CHARS) throw ManifestException(ManifestProblem.TooLarge)
        val text = script.removePrefix("\uFEFF").trimStart()
        if (!text.startsWith("/*")) throw ManifestException(ManifestProblem.MissingHeader)
        val opening = comments(text).firstOrNull() ?: throw ManifestException(ManifestProblem.MissingHeader)
        val tags = readTags(opening, language)
        val api = tags.value("neri")
        if (api != null) return parseNeri(tags.map { (name, value) -> name to if (name in TRANSLATED) words.fill(value) else value }, api, language, words)
        val named = findNamed(text, readTags(opening, ""))
        return parseLx(named, knownName.ifEmpty { LX_DEFAULT_NAME + sha256Hex(script).take(LX_DEFAULT_NAME_CHARS) }, language)
    }

    /** 有人在脚本前面垫一段兼容代码，写着名字的那段注释就不在开头了 */
    private fun findNamed(text: String, opening: List<Pair<String, String>>): List<Pair<String, String>> {
        if (opening.value("name") != null) return opening
        return comments(text).map { readTags(it, "") }.firstOrNull { it.value("name") != null } ?: opening
    }

    /** 逐段向后找，只扫一遍。换成正则的话，写了很多开头却没有结尾的文件能让它一直回头重找 */
    private fun comments(text: String): Sequence<String> = sequence {
        var start = text.indexOf("/*")
        while (start >= 0) {
            val end = text.indexOf("*/", start + 2)
            if (end < 0) break
            yield(text.substring(start + 2, end))
            start = text.indexOf("/*", end + 2)
        }
    }

    private fun readTags(comment: String, language: String): List<Pair<String, String>> =
        localize(comment.lineSequence().mapNotNull { line ->
            tag.matchEntire(line)?.destructured?.let { (name, value) -> name to value.trim() }
        }.toList(), language)

    /** 整个值就是 `%键%` 才换，找不到时原样留着，一眼就能看出漏了哪一句 */
    private fun Map<String, String>.fill(value: String): String = wordKey.matchEntire(value)?.let { this[it.groupValues[1]] } ?: value

    private fun parseNeri(tags: List<Pair<String, String>>, api: String, language: String, words: Map<String, String>): ModManifest {
        val level = api.toIntOrNull()?.takeIf { it in 1..API_LEVEL }
            ?: throw ManifestException(ManifestProblem.UnsupportedApi, api)
        val id = readId(tags)
        val declared = tags.filter { it.first == "permission" }.map { it.second.split(whitespace) }
        val permissions = declared.map { readPermission(it.first()) }.distinct()
        val hosts = readHosts(declared, permissions)
        return ModManifest(
            id = id,
            kind = ModKind.Neri,
            name = tags.value("name")?.take(MAX_FIELD_CHARS) ?: throw ManifestException(ManifestProblem.MissingName),
            version = tags.field("version"),
            author = tags.field("author"),
            description = tags.field("description"),
            homepage = tags.httpUrl("homepage"),
            updateUrl = parseUpdateUrl(tags),
            api = level,
            permissions = permissions.map(ModPermission::id),
            networkHosts = hosts,
            settings = parseSettings(tags, language, words),
            icon = readIcon(tags),
            color = tags.field("color")
        )
    }

    private fun readId(tags: List<Pair<String, String>>): String {
        val id = tags.value("id").orEmpty()
        if (!isValidId(id)) throw ManifestException(ManifestProblem.InvalidId, id)
        return id
    }

    private fun readPermission(id: String): ModPermission =
        ModPermission.find(id) ?: throw ManifestException(ManifestProblem.UnknownPermission, id)

    /** 要联网就得写明网站。只有带登录的模组可以不写，它的地址由用户在登录表单里填 */
    private fun readHosts(declared: List<List<String>>, permissions: List<ModPermission>): List<String> {
        val hosts = declared.filter { it.first() == ModPermission.Network.id }.flatMap { it.drop(1) }.distinct()
        val missing = hosts.isEmpty() && ModPermission.Network in permissions && ModPermission.Account !in permissions
        if (missing) throw ManifestException(ManifestProblem.InvalidHost, ModPermission.Network.id)
        requireHosts(hosts)
        return hosts
    }

    private fun requireHosts(hosts: List<String>) = hosts.forEach { host ->
        if (NetworkRule.parse(host) == null) throw ManifestException(ManifestProblem.InvalidHost, host)
    }

    /** 图标只影响好不好看，写错了不拦着安装 */
    private fun readIcon(tags: List<Pair<String, String>>): String =
        tags.value("icon").orEmpty().takeIf { it.length <= MAX_ICON_CHARS }.orEmpty()

    /** 洛雪脚本没有权限声明，按协议它必须能访问任意地址，安装时如实告诉用户 */
    private fun parseLx(original: List<Pair<String, String>>, defaultName: String, language: String): ModManifest {
        // 标识由原本的名字和作者算出，不能随界面语言变化
        val name = (original.value("name") ?: defaultName).take(MAX_LX_NAME_CHARS)
        val author = original.field("author")
        val tags = localize(original, language)
        return ModManifest(
            id = "lx." + sha256Hex("$name\n$author").take(LX_ID_CHARS),
            kind = ModKind.Lx,
            name = tags.value("name")?.take(MAX_LX_NAME_CHARS) ?: name,
            version = tags.field("version"),
            author = tags.field("author"),
            description = tags.field("description"),
            homepage = tags.httpUrl("homepage"),
            permissions = listOf(ModPermission.Network.id, ModPermission.Source.id),
            networkHosts = listOf(NetworkRule.ANY)
        )
    }

    private fun parseUpdateUrl(tags: List<Pair<String, String>>): String {
        val url = tags.value("update") ?: return ""
        // 更新会替换将要执行的代码，明文地址会让同一网络里的人有机会掉包
        if (!url.startsWith("https://")) throw ManifestException(ManifestProblem.InvalidUpdateUrl, url)
        return url
    }

    private fun parseSettings(tags: List<Pair<String, String>>, language: String, words: Map<String, String>): List<ModSetting> {
        val settings = tags.filter { it.first == "setting" }.map { (_, text) ->
            val setting = try {
                json.decodeFromJsonElement<ModSetting>(fill(localize(json.parseToJsonElement(text), language), words))
            } catch (error: SerializationException) {
                // 整行都不是 JSON 时解析器说的位置没有意义，直接指出是哪一行
                val detail = if (text.startsWith('{')) error.message.orEmpty().lineSequence().first() else text
                throw ManifestException(ManifestProblem.InvalidSetting, detail)
            }
            if (!isValid(setting)) throw ManifestException(ManifestProblem.InvalidSetting, setting.key)
            setting
        }
        if (settings.size > MAX_SETTINGS || settings.distinctBy(ModSetting::key).size != settings.size) {
            throw ManifestException(ManifestProblem.InvalidSetting, "duplicate key or more than $MAX_SETTINGS settings")
        }
        return settings
    }

    /** 把当前语言的写法提到最前面，后面按名字取值时自然先取到它。权限和主机不分语言，不然换个语言就多出没问过用户的权限 */
    private fun localize(tags: List<Pair<String, String>>, language: String): List<Pair<String, String>> {
        val translated = suffixes(language).flatMap { suffix ->
            tags.mapNotNull { (name, value) ->
                if (name.endsWith(suffix)) (name.removeSuffix(suffix) to value).takeIf { it.first in TRANSLATED } else null
            }
        }
        return translated + tags
    }

    private fun localize(element: JsonElement, language: String): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map { localize(it, language) })
        is JsonObject -> JsonObject(element.mapValues { (name, value) ->
            suffixes(language).firstNotNullOfOrNull { element[name + it] } ?: localize(value, language)
        })
        else -> element
    }

    private fun fill(element: JsonElement, words: Map<String, String>): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map { fill(it, words) })
        is JsonObject -> JsonObject(element.mapValues { fill(it.value, words) })
        is JsonPrimitive -> if (element.isString) JsonPrimitive(words.fill(element.content)) else element
    }

    private fun suffixes(language: String): List<String> = modLanguages(language).map { ":$it" }

    internal fun isValid(setting: ModSetting): Boolean {
        if (!settingKey.matches(setting.key) || setting.title.isBlank()) return false
        return when (setting.type) {
            ModSettingType.Select -> setting.options.isNotEmpty()
            ModSettingType.Slider -> isSliderRange(setting)
            ModSettingType.Switch, ModSettingType.Text, ModSettingType.Button -> true
        }
    }

    /** 界面上的滑块用单精度，两端在那里要仍然是两个不同的有限数 */
    private fun isSliderRange(setting: ModSetting): Boolean {
        val numbers = listOf(setting.min, setting.max, setting.step).map(Double::toFloat)
        return numbers.all(Float::isFinite) && numbers[0] < numbers[1] && setting.step >= 0.0
    }

    private fun List<Pair<String, String>>.value(name: String): String? =
        firstOrNull { it.first == name && it.second.isNotEmpty() }?.second

    private fun List<Pair<String, String>>.field(name: String): String = value(name).orEmpty().take(MAX_FIELD_CHARS)

    private fun List<Pair<String, String>>.httpUrl(name: String): String =
        value(name)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()

    fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private val TRANSLATED = setOf("name", "description", "author", "homepage")
    private const val ID_CHARS = 64
    private val whitespace = Regex("\\s+")
    private val wordKey = Regex("%([\\w.-]+)%")
}
