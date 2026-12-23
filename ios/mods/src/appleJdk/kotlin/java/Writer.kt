@file:Suppress("PackageDirectoryMismatch")

package java.io

/** 只用来把文本写成 UTF-8 */
class Writer internal constructor(private val target: OutputStream) {
    fun write(text: String) = target.write(text.encodeToByteArray())
    fun flush() = target.flush()
}
