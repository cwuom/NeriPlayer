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

internal fun pinyinOf(char: Char): String =
    pinyins[char] ?: transform(transform(char.toString(), null), "Latin-ASCII").filter(Char::isLetter).also { pinyins[char] = it }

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
