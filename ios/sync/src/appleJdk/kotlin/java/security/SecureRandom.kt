@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.security

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.arc4random
import platform.posix.arc4random_buf
import platform.posix.arc4random_uniform

/** 系统的安全随机数，不需要种子，任何线程都能用 */
class SecureRandom {
    fun nextBytes(bytes: ByteArray) {
        if (bytes.isNotEmpty()) bytes.usePinned { arc4random_buf(it.addressOf(0), bytes.size.convert()) }
    }

    fun nextInt(): Int = arc4random().toInt()
    fun nextInt(bound: Int): Int = arc4random_uniform(bound.convert()).toInt()
}
