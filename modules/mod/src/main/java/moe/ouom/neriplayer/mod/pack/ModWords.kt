package moe.ouom.neriplayer.mod.pack

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.modLanguages

/**
 * 包里 `i18n/<语言>.json` 的文字
 *
 * 里面可以分组，`{"login": {"title": "登录"}}` 的键是 `login.title`。缺哪一句，就从排在后面的语言里补哪一句
 */
object ModWords {
    fun isWords(path: String): Boolean = path.startsWith(PackPaths.WORDS) && PackPaths.extension(path) == "json"

    fun read(code: ModCode, language: String): Map<String, String> = read(code.sizes.keys, language) { code.text(it).orEmpty() }

    internal fun read(paths: Set<String>, language: String, text: (String) -> String): Map<String, String> {
        val files = paths.filter(::isWords)
        if (files.isEmpty()) return emptyMap()
        val wanted = modLanguages(language) + "en"
        fun rank(path: String) = wanted.indexOfFirst { it.equals(languageOf(path), ignoreCase = true) }.let { if (it < 0) wanted.size else it }
        // 排在前面的语言最后写入，盖住后面的
        return files.sortedByDescending(::rank).fold(LinkedHashMap()) { words, path -> words.apply { putAll(parse(path, text(path))) } }
    }

    fun languageOf(path: String): String = path.substringAfterLast('/').substringBeforeLast('.')

    internal fun parse(path: String, text: String): Map<String, String> {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (error: SerializationException) {
            throw ManifestException(ManifestProblem.InvalidWords, "$path: ${error.message.orEmpty().lineSequence().first()}")
        } ?: throw ManifestException(ManifestProblem.InvalidWords, "$path: expected { \"key\": \"text\" }")
        return buildMap { collect(path, "", root, this) }
    }

    private fun collect(path: String, prefix: String, group: JsonObject, words: MutableMap<String, String>) {
        for ((name, value) in group) when (value) {
            is JsonObject -> collect(path, "$prefix$name.", value, words)
            is JsonPrimitive -> words["$prefix$name"] = value.content
            else -> throw ManifestException(ManifestProblem.InvalidWords, "$path: $prefix$name is not a text")
        }
    }
}
