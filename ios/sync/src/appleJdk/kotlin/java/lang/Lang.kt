@file:Suppress("PackageDirectoryMismatch")

package java.lang

object Long {
    fun toHexString(value: kotlin.Long): String = value.toULong().toString(16)
    fun parseUnsignedLong(text: String, radix: Int): kotlin.Long = text.toULong(radix).toLong()
}
