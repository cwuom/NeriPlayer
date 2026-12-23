@file:Suppress("PackageDirectoryMismatch")

package java.text

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping

object Normalizer {
    enum class Form { NFC, NFD, NFKC, NFKD }

    /** 纯 ASCII 本来就是规范形式，不必转成 NSString 再转回来 */
    fun normalize(text: CharSequence, form: Form): String {
        val source = text.toString()
        if (source.all { it.code < 0x80 }) return source
        @Suppress("CAST_NEVER_SUCCEEDS")
        val native = source as NSString
        return when (form) {
            Form.NFC -> native.precomposedStringWithCanonicalMapping
            Form.NFD -> native.decomposedStringWithCanonicalMapping
            Form.NFKC -> native.precomposedStringWithCompatibilityMapping
            Form.NFKD -> native.decomposedStringWithCompatibilityMapping
        }
    }
}
