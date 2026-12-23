package moe.ouom.neriplayer.architecture

import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import moe.ouom.neriplayer.common.locale.LanguageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LocalizedResourceConsistencyTest {
    private val projectRoot = LocalManagementLineBudget.findProjectRoot(
        File(System.getProperty("user.dir") ?: ".")
    )
    private val resourceRoots = listOf(
        "app/src/main/res",
        "modules/common/src/main/res",
        "modules/playback/runtime/src/main/res",
        "modules/download/runtime/src/main/res"
    ).filter { File(projectRoot, "$it/values-zh").isDirectory }

    @Test
    fun `every supported language has a resource folder and no other folder exists`() {
        val expected = (LanguageManager.Language.translated - LanguageManager.Language.ENGLISH)
            .map { resourceQualifier(it) }.toSet()
        resourceRoots.forEach { path ->
            val folders = File(projectRoot, path).list().orEmpty()
                .filter { LANGUAGE_FOLDER.matches(it) && File(projectRoot, "$path/$it").hasText() }.toSet()
            assertEquals("$path 语言目录", expected, folders)
        }
    }

    @Test
    fun `languages offered by the system settings and packed into the app match the language list`() {
        val expected = LanguageManager.Language.translated.map { it.code }.toSet()
        val offered = Regex("""android:name="([^"]+)"""")
            .findAll(File(projectRoot, "app/src/main/res/xml/locales_config.xml").readText())
            .map { it.groupValues[1] }.toSet()
        val packed = Regex("""localeFilters \+= setOf\(([^)]*)\)""")
            .find(File(projectRoot, ANDROID_CONVENTION).readText())!!.groupValues[1]
            .split(',').map { it.trim().trim('"') }.filter(String::isNotEmpty).toSet()

        assertEquals(expected, offered)
        val folders = (LanguageManager.Language.translated - LanguageManager.Language.ENGLISH).map { resourceQualifier(it) }
        assertEquals(folders.map { it.removePrefix("values-") }.toSet() + "en", packed)
    }

    @Test
    fun `translations retain resource keys and compatible format arguments`() {
        forEachTranslation { path, language, defaults, translated ->
            val qualifier = resourceQualifier(language)
            val expectedKeys = if (language == LanguageManager.Language.CHINESE) defaults
            else defaults.filterValues { !it.englishOnly }
            assertEquals("$path $qualifier 资源键", expectedKeys.keys, translated.keys)
            translated.forEach { (key, localized) ->
                val resource = defaults.getValue(key)
                assertEquals("$path $key formatted", resource.formatted, localized.formatted)
                if (resource.formatted) assertCompatibleArguments("$path $qualifier $key", resource, localized)
            }
        }
    }

    @Test
    fun `plurals cover the forms of the language`() {
        forEachTranslation { path, language, _, translated ->
            translated.filterKeys { it.startsWith("plurals/") }.forEach { (key, resource) ->
                val missing = PluralRules.getValue(language) - resource.forms.keys
                assertTrue("$path ${language.code} $key 缺少复数形式 $missing", missing.isEmpty())
            }
        }
    }

    @Test
    fun `only Chinese and Japanese text contains Han characters`() {
        val withoutHan = LanguageManager.Language.translated - setOf(
            LanguageManager.Language.CHINESE,
            LanguageManager.Language.CHINESE_TRADITIONAL,
            LanguageManager.Language.JAPANESE
        )
        resourceRoots.forEach { path ->
            withoutHan.forEach { language ->
                readResources(path, resourceQualifier(language)).forEach { (key, resource) ->
                    resource.forms.forEach { (quantity, text) ->
                        assertTrue(
                            "$path ${language.code} $key $quantity 包含未翻译中文: $text",
                            !CHINESE_CHARACTER.containsMatchIn(text)
                        )
                    }
                }
            }
        }
    }

    private fun forEachTranslation(
        check: (
            path: String,
            language: LanguageManager.Language,
            defaults: Map<String, ResourceText>,
            translated: Map<String, ResourceText>
        ) -> Unit
    ) = resourceRoots.forEach { path ->
        val defaults = readResources(path, "values")
        (LanguageManager.Language.translated - LanguageManager.Language.ENGLISH).forEach { language ->
            check(path, language, defaults, readResources(path, resourceQualifier(language)))
        }
    }

    private fun assertCompatibleArguments(label: String, default: ResourceText, localized: ResourceText) {
        assertEquals(
            "$label other 格式参数",
            formatArguments(default.forms.getValue("other")),
            formatArguments(localized.forms.getValue("other"))
        )
        val argumentTypes = mutableMapOf<Int, String>()
        (default.forms.values + localized.forms.values).forEach { text ->
            formatArguments(text).forEach { (index, type) ->
                val previous = argumentTypes.putIfAbsent(index, type)
                assertTrue("$label 参数 $index 类型冲突", previous == null || previous == type)
            }
        }
    }

    /** 英文放在默认目录，没有翻译的语言也显示英文 */
    private fun resourceQualifier(language: LanguageManager.Language): String = when (language) {
        LanguageManager.Language.ENGLISH -> "values"
        LanguageManager.Language.CHINESE_TRADITIONAL -> "values-b+zh+Hant"
        LanguageManager.Language.INDONESIAN -> "values-in"
        else -> "values-${language.code}"
    }

    private fun File.hasText(): Boolean = listFiles().orEmpty().any { it.extension == "xml" && "<string" in it.readText() }

    private fun readResources(path: String, qualifier: String): Map<String, ResourceText> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val result = sortedMapOf<String, ResourceText>()
        File(projectRoot, "$path/$qualifier").listFiles().orEmpty()
            .filter { it.extension == "xml" }
            .sortedBy { it.name }
            .forEach { file ->
                val document = factory.newDocumentBuilder().parse(file).documentElement
                val nodes = document.childNodes
                for (index in 0 until nodes.length) {
                    val element = nodes.item(index) as? Element ?: continue
                    if (element.tagName !in setOf("string", "plurals") ||
                        element.getAttribute("translatable") == "false"
                    ) continue
                    val key = "${element.tagName}/${element.getAttribute("name")}"
                    val forms = if (element.tagName == "string") {
                        mapOf("other" to element.textContent)
                    } else {
                        val items = element.getElementsByTagName("item")
                        buildMap {
                            for (itemIndex in 0 until items.length) {
                                val item = items.item(itemIndex) as Element
                                val quantity = item.getAttribute("quantity")
                                check(put(quantity, item.textContent) == null) {
                                    "$file $key 重复 quantity: $quantity"
                                }
                            }
                        }
                    }
                    check("other" in forms) { "$file $key 缺少 other 文案" }
                    val resource = ResourceText(
                        forms = forms,
                        formatted = element.getAttribute("formatted") != "false",
                        englishOnly = element.ignoresMissingTranslation || document.ignoresMissingTranslation
                    )
                    check(result.put(key, resource) == null) {
                        "$path $qualifier 资源键重复: $key"
                    }
                }
            }
        assertTrue("$path $qualifier 缺少文案", result.isNotEmpty())
        return result
    }

    private fun formatArguments(text: String): Map<Int, String> {
        var nextIndex = 0
        return buildMap {
            FORMAT_ARGUMENT.findAll(text).forEach { match ->
                val type = match.groupValues[2]
                if (type == "%" || type == "n") return@forEach
                val explicitIndex = match.groupValues[1].toIntOrNull()
                val index = explicitIndex ?: ++nextIndex
                val previous = put(index, type)
                check(previous == null || previous == type) { "格式参数 $index 类型冲突: $text" }
            }
        }
    }

    // 只给开发者看的文字不翻译，在默认目录里用这个标记放行
    private val Element.ignoresMissingTranslation: Boolean
        get() = "MissingTranslation" in getAttribute("tools:ignore")

    private class ResourceText(val forms: Map<String, String>, val formatted: Boolean, val englishOnly: Boolean)

    private companion object {
        const val ANDROID_CONVENTION =
            "build-logic/convention/src/main/kotlin/build-logic.android.application.gradle.kts"
        val FORMAT_ARGUMENT = Regex("%(?:(\\d+)\\$)?[-#+ 0,(<]*\\d*(?:\\.\\d+)?([a-zA-Z%])")
        val CHINESE_CHARACTER = Regex("\\p{IsHan}")
        val LANGUAGE_FOLDER = Regex("values-(?:[a-z]{2}|b\\+.+)")
        val PluralRules = LanguageManager.Language.translated.associateWith { language ->
            when (language) {
                LanguageManager.Language.CHINESE,
                LanguageManager.Language.CHINESE_TRADITIONAL,
                LanguageManager.Language.JAPANESE,
                LanguageManager.Language.KOREAN,
                LanguageManager.Language.INDONESIAN,
                LanguageManager.Language.VIETNAMESE,
                LanguageManager.Language.THAI -> setOf("other")
                LanguageManager.Language.RUSSIAN -> setOf("one", "few", "many", "other")
                else -> setOf("one", "other")
            }
        }
    }
}
