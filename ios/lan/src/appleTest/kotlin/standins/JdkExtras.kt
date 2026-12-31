@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.InputStream
import java.nio.ByteBuffer

fun ByteBuffer.putDouble(value: Double): ByteBuffer = putLong(value.toRawBits())

class TextLines(private val input: InputStream) : AutoCloseable {
    fun readLines(): List<String> = input.readBytes().decodeToString().removeSuffix("\n").split('\n')
    override fun close() = input.close()
}

fun InputStream.bufferedReader(): TextLines = TextLines(this)

@Suppress("UnusedReceiverParameter")
fun java.util.concurrent.Executors.newFixedThreadPool(@Suppress("UNUSED_PARAMETER") size: Int) = java.util.concurrent.ExecutorService()
