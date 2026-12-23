@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.InputStream
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import okio.BufferedSource
import platform.Foundation.NSData
import platform.Foundation.create

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    return ByteArray(size).also { array -> array.usePinned { platform.posix.memcpy(it.addressOf(0), bytes, length) } }
}

/** okio 在 JVM 上自带的那个扩展 */
fun BufferedSource.inputStream(): InputStream = object : InputStream() {
    private val source = this@inputStream
    override fun read(): Int = if (source.exhausted()) -1 else source.readByte().toInt() and 0xff
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = source.read(bytes, offset, length)
    override fun close() = source.close()
}
