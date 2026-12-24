@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.security

import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.checkRange
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5_CTX
import platform.CoreCrypto.CC_MD5_Final
import platform.CoreCrypto.CC_MD5_Init
import platform.CoreCrypto.CC_MD5_Update
import platform.CoreCrypto.CC_SHA1_CTX
import platform.CoreCrypto.CC_SHA1_Final
import platform.CoreCrypto.CC_SHA1_Init
import platform.CoreCrypto.CC_SHA1_Update
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.CoreCrypto.CC_SHA512_CTX
import platform.CoreCrypto.CC_SHA512_Final
import platform.CoreCrypto.CC_SHA512_Init
import platform.CoreCrypto.CC_SHA512_Update

class NoSuchAlgorithmException(name: String) : Exception("unsupported digest: $name")

/** 系统自带的哈希实现，大文件走硬件加速 */
@OptIn(ExperimentalNativeApi::class)
class MessageDigest private constructor(private val engine: Engine) {
    @Suppress("unused")
    private val cleaner = createCleaner(engine) { it.release() }

    fun update(value: Byte) = engine.update(byteArrayOf(value), 0, 1)
    fun update(bytes: ByteArray) = engine.update(bytes, 0, bytes.size)
    fun update(bytes: ByteArray, offset: Int, length: Int) = engine.update(bytes, offset, length)
    fun digest(): ByteArray = engine.finish()

    fun digest(bytes: ByteArray): ByteArray {
        update(bytes)
        return digest()
    }

    fun reset() = engine.reset()

    internal abstract class Engine {
        abstract fun reset()
        abstract fun update(bytes: ByteArray, offset: Int, length: Int)
        abstract fun finish(): ByteArray
        abstract fun release()
    }

    private class Sha256 : Engine() {
        private val context: CPointer<CC_SHA256_CTX> = nativeHeap.alloc<CC_SHA256_CTX>().ptr
        init { reset() }
        override fun reset() { CC_SHA256_Init(context) }
        override fun update(bytes: ByteArray, offset: Int, length: Int) {
            checkRange(bytes, offset, length)
            if (length > 0) bytes.usePinned { CC_SHA256_Update(context, it.addressOf(offset), length.convert()) }
        }
        override fun finish(): ByteArray = ByteArray(32).also { out ->
            out.usePinned { CC_SHA256_Final(it.addressOf(0).reinterpret(), context) }
            reset()
        }
        override fun release() = nativeHeap.free(context)
    }

    private class Sha512 : Engine() {
        private val context: CPointer<CC_SHA512_CTX> = nativeHeap.alloc<CC_SHA512_CTX>().ptr
        init { reset() }
        override fun reset() { CC_SHA512_Init(context) }
        override fun update(bytes: ByteArray, offset: Int, length: Int) {
            checkRange(bytes, offset, length)
            if (length > 0) bytes.usePinned { CC_SHA512_Update(context, it.addressOf(offset), length.convert()) }
        }
        override fun finish(): ByteArray = ByteArray(64).also { out ->
            out.usePinned { CC_SHA512_Final(it.addressOf(0).reinterpret(), context) }
            reset()
        }
        override fun release() = nativeHeap.free(context)
    }

    private class Sha1 : Engine() {
        private val context: CPointer<CC_SHA1_CTX> = nativeHeap.alloc<CC_SHA1_CTX>().ptr
        init { reset() }
        override fun reset() { CC_SHA1_Init(context) }
        override fun update(bytes: ByteArray, offset: Int, length: Int) {
            checkRange(bytes, offset, length)
            if (length > 0) bytes.usePinned { CC_SHA1_Update(context, it.addressOf(offset), length.convert()) }
        }
        override fun finish(): ByteArray = ByteArray(20).also { out ->
            out.usePinned { CC_SHA1_Final(it.addressOf(0).reinterpret(), context) }
            reset()
        }
        override fun release() = nativeHeap.free(context)
    }

    private class Md5 : Engine() {
        private val context: CPointer<CC_MD5_CTX> = nativeHeap.alloc<CC_MD5_CTX>().ptr
        init { reset() }
        override fun reset() { CC_MD5_Init(context) }
        override fun update(bytes: ByteArray, offset: Int, length: Int) {
            checkRange(bytes, offset, length)
            if (length > 0) bytes.usePinned { CC_MD5_Update(context, it.addressOf(offset), length.convert()) }
        }
        override fun finish(): ByteArray = ByteArray(16).also { out ->
            out.usePinned { CC_MD5_Final(it.addressOf(0).reinterpret(), context) }
            reset()
        }
        override fun release() = nativeHeap.free(context)
    }

    companion object {
        fun getInstance(name: String): MessageDigest = MessageDigest(
            when (name.uppercase()) {
                "SHA-256" -> Sha256()
                "SHA-512" -> Sha512()
                "SHA-1", "SHA1" -> Sha1()
                "MD5" -> Md5()
                else -> throw NoSuchAlgorithmException(name)
            }
        )

        /** 比较口令用，不管在哪一位不同都花一样的时间 */
        fun isEqual(left: ByteArray, right: ByteArray): Boolean {
            var difference = left.size xor right.size
            for (index in left.indices) difference = difference or (left[index].toInt() xor (right.getOrNull(index)?.toInt() ?: 0))
            return difference == 0
        }
    }
}

class DigestInputStream(source: InputStream, val messageDigest: MessageDigest) : FilterInputStream(source) {
    override fun read(): Int = `in`.read().also { if (it >= 0) messageDigest.update(it.toByte()) }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        `in`.read(bytes, offset, length).also { if (it > 0) messageDigest.update(bytes, offset, it) }

    override fun skip(count: Long): Long {
        val buffer = ByteArray(minOf(count, 8192L).toInt().coerceAtLeast(1))
        var left = count
        while (left > 0) {
            val read = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) break
            left -= read
        }
        return count - left
    }
}

class DigestOutputStream(target: OutputStream, val messageDigest: MessageDigest) : FilterOutputStream(target) {
    override fun write(value: Int) {
        out.write(value)
        messageDigest.update(value.toByte())
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        out.write(bytes, offset, length)
        messageDigest.update(bytes, offset, length)
    }
}
