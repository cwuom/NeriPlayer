@file:Suppress("PackageDirectoryMismatch")

package java.io

import java.nio.charset.Charset

/** JSON 的结构字符都是 ASCII，按字节交给解析器就行，字符串内容由它自己解码 */
class InputStreamReader(input: InputStream, charset: Charset) : Closeable {
    private val source = input.buffered()

    init { require(charset == Charset.UTF_8) { "only UTF-8 is supported" } }

    internal fun readByte(): Int = source.read()
    override fun close() = source.close()
}
