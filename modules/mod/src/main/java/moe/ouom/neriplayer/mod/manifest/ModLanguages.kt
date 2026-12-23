package moe.ouom.neriplayer.mod.manifest

import java.util.Locale

private val TRADITIONAL_REGIONS = setOf("TW", "HK", "MO")
private val TRADITIONAL_TAGS = listOf("zh-Hant", "zh-TW", "zh-HK")

/**
 * 模组写给界面语言 [tag] 的文字按这个顺序找，越靠前越优先：完整标签、繁体中文的其他写法、主语言，
 * 都没有时中文以外的语言用英文。应用有 15 种语言，模组多半只写中文和英文
 */
internal fun modLanguages(tag: String): List<String> {
    if (tag.isEmpty()) return emptyList()
    val main = tag.substringBefore('-')
    val locale = Locale.forLanguageTag(tag)
    val traditional = main == "zh" && (locale.script == "Hant" || locale.country in TRADITIONAL_REGIONS)
    return buildList {
        add(tag)
        if (traditional) addAll(TRADITIONAL_TAGS)
        add(main)
        if (main != "zh") add("en")
    }.distinct()
}
