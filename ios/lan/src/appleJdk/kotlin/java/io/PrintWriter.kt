@file:Suppress("PackageDirectoryMismatch")

package java.io

/** 只用来攒响应头 */
class PrintWriter {
    private val text = StringBuilder()
    fun print(value: String) { text.append(value) }
    override fun toString(): String = text.toString()
}
