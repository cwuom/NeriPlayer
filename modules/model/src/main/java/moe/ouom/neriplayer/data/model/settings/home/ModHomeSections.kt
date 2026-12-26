package moe.ouom.neriplayer.data.model.settings.home

import java.net.URLEncoder

/** 首页的顺序里模组分区的开头，后面是模组编号和分区编号 */
const val MOD_HOME_PREFIX = "mod:"

/** 换过很多次分区的模组不能让设置一直变长 */
private const val MAX_KEPT = 200

/** 分区编号是模组写的，顺序用逗号连起来存，所以要先编码 */
fun modHomeKey(modId: String, sectionId: String): String = "$MOD_HOME_PREFIX$modId:" + URLEncoder.encode(sectionId, "UTF-8")

fun isModHomeKey(key: String): Boolean = key.startsWith(MOD_HOME_PREFIX)

/** 和 [parseHomeSectionOrder] 一样，但是留着模组的分区。它们现在还在不在由显示的地方判断 */
fun parseHomeOrderWithMods(raw: String?, defaults: List<String>): List<String> {
    val saved = splitHomeKeys(raw).filter { it in defaults || isModHomeKey(it) }
    return withMissingHomeSections(saved, defaults)
}

/** 隐藏了的模组分区 */
fun parseHiddenModHome(raw: String?): Set<String> = splitHomeKeys(raw).filterTo(LinkedHashSet(), ::isModHomeKey)

/** 藏起或者重新显示一个模组分区以后要存的值 */
fun hiddenModHomeAfter(raw: String?, key: String, visible: Boolean): String {
    val others = parseHiddenModHome(raw) - key
    return encodeHomeSectionHidden((if (visible) others else others + key).toList().takeLast(MAX_KEPT).toSet())
}

/** 首页显示的顺序，[sections] 是现在有的模组分区。没排过的接在继续播放后面 */
fun homeOrderWithMods(order: List<String>, sections: List<String>): List<String> = placed(order, sections) { false }

/** 把拖动后的 [reordered] 合并回完整的顺序。[isKept] 说哪些现在看不到的模组分区要留着位置 */
fun homeOrderAfterReorder(order: List<String>, reordered: List<String>, isKept: (String) -> Boolean): List<String> {
    val merged = mergeVisibleHomeSectionOrder(placed(order, reordered.filter(::isModHomeKey), isKept), reordered)
    val away = merged.filter { isModHomeKey(it) && it !in reordered }.drop(MAX_KEPT).toSet()
    return merged.filterNot(away::contains)
}

private fun placed(order: List<String>, sections: List<String>, isKept: (String) -> Boolean): List<String> {
    val known = order.filter { !isModHomeKey(it) || it in sections || isKept(it) }.distinct()
    val anchor = known.indexOf(HomeMajorSectionIds.CONTINUE) + 1
    return known.take(anchor) + (sections - known.toSet()) + known.drop(anchor)
}

/** 分区属于哪个模组 */
fun modOfHomeKey(key: String): String = key.removePrefix(MOD_HOME_PREFIX).substringBefore(':')

private fun splitHomeKeys(raw: String?): List<String> = raw.orEmpty().split(",").map(String::trim).filter(String::isNotEmpty).distinct()
