@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.File

/* 只有模组用到的那几个不用 import 的名字，其余在同步模块里 */

/** 值也对得上才删 */
fun <K, V> MutableMap<K, V>.remove(key: K, value: V): Boolean = (containsKey(key) && this[key] == value).also { if (it) remove(key) }

private val identifierStarts = setOf(CharCategory.LETTER_NUMBER, CharCategory.CURRENCY_SYMBOL, CharCategory.CONNECTOR_PUNCTUATION)
private val identifierParts = setOf(CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.COMBINING_SPACING_MARK, CharCategory.NON_SPACING_MARK, CharCategory.FORMAT)

fun Char.isJavaIdentifierStart(): Boolean = isLetter() || category in identifierStarts

fun Char.isJavaIdentifierPart(): Boolean =
    isJavaIdentifierStart() || category in identifierParts || code in 0..8 || code in 0x0e..0x1b || code in 0x7f..0x9f

fun File.copyTo(target: File, overwrite: Boolean): File {
    if (!overwrite && target.exists()) throw java.nio.file.FileAlreadyExistsException(target.path)
    return target.also { it.writeBytes(readBytes()) }
}

fun Double.toBigDecimal(): java.math.BigDecimal = java.math.BigDecimal.parse(toString())
fun Long.toBigDecimal(): java.math.BigDecimal = java.math.BigDecimal.parse(toString())

fun java.io.OutputStream.bufferedWriter(@Suppress("UNUSED_PARAMETER") charset: java.nio.charset.Charset): java.io.Writer = java.io.Writer(this)
