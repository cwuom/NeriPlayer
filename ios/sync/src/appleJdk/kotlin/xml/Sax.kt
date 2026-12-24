@file:Suppress("PackageDirectoryMismatch")

package org.xml.sax

import java.io.InputStream
import java.nio.charset.Charset

class SAXException(message: String) : Exception(message)

class InputSource(private val stream: InputStream) {
    var encoding: String? = null

    internal fun text(): String = stream.readBytes().let { Charset.forName(encoding ?: "UTF-8").decode(it, 0, it.size) }
}
