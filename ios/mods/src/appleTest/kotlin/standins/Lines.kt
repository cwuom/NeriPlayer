@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.InputStream

/** 边到边读，连接一直开着也能读出第一行 */
class ArrivingLines(private val input: InputStream) {
    fun readLine(): String = buildString {
        while (true) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }
}

fun InputStream.bufferedReader(): ArrivingLines = ArrivingLines(this)
