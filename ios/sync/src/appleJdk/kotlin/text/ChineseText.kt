@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.kmp.text

import java.util.concurrent.ConcurrentHashMap
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateMutableCopy
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFStringTransform
import platform.CoreFoundation.kCFStringTransformToLatin
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain

internal fun toSimplifiedChinese(text: String): String = transform(text, "Traditional-Simplified")

/** 系统转换一个字要几十微秒，歌单排序会反复问到同一批字 */
private val pinyins = ConcurrentHashMap<Char, String>()

/** 系统表里这些字给的是少见的读音，照它搜不到“佛系少女”“勒索” */
private val everyday = mapOf(
    '佛' to "fo", '刹' to "cha", '勒' to "le", '呱' to "gua", '咳' to "ke", '嚼' to "jiao", '地' to "di", '埔' to "pu", '拓' to "tuo",
    '晟' to "sheng", '泊' to "bo", '湫' to "qiu", '爪' to "zhua", '琢' to "zhuo", '翟' to "zhai", '茄' to "qie", '藉' to "jie"
)

internal fun pinyinOf(char: Char): String = pinyins[char] ?: (everyday[char] ?: spell(char)).also { pinyins[char] = it }

/** 去掉声调以前先把 ü 换成 v：输入法里就是这么打的，直接去掉声调会变成 u，“女”和“怒”就分不开了 */
private fun spell(char: Char): String =
    transform(transform(char.toString(), null).map { if (it in "üǖǘǚǜ") 'v' else it }.joinToString(""), "Latin-ASCII").filter(Char::isLetter)

/** [id] 为空时转成拉丁字母 */
@Suppress("UNCHECKED_CAST")
private fun transform(text: String, id: String?): String {
    val source = CFBridgingRetain(text) as CFStringRef
    val name = id?.let { CFBridgingRetain(it) as CFStringRef }
    val result = CFStringCreateMutableCopy(null, 0, source)
    CFStringTransform(result, null, name ?: kCFStringTransformToLatin, false)
    CFRelease(source)
    name?.let(::CFRelease)
    return CFBridgingRelease(result) as String
}
