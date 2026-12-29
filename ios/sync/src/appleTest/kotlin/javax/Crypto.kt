@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package javax.crypto

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.posix.size_tVar

/** 测试里解开识曲指纹用。只会用 ECB 解密，正好拿系统的实现核对我们自己写的加密 */
class Cipher private constructor() {
    private var key = ByteArray(0)

    fun init(mode: Int, secret: javax.crypto.spec.SecretKeySpec) {
        require(mode == DECRYPT_MODE) { "only decrypts" }
        key = secret.bytes
    }

    fun doFinal(sealed: ByteArray): ByteArray {
        val plain = ByteArray(sealed.size)
        val size = memScoped {
            val moved = alloc<size_tVar>()
            val status = plain.usePinned { target ->
                CCCrypt(
                    kCCDecrypt, kCCAlgorithmAES, (kCCOptionPKCS7Padding or kCCOptionECBMode), key.refTo(0), key.size.convert(), null,
                    sealed.refTo(0), sealed.size.convert(), target.addressOf(0), plain.size.convert(), moved.ptr
                )
            }
            check(status == kCCSuccess) { "cannot decrypt: $status" }
            moved.value.toInt()
        }
        return plain.copyOf(size)
    }

    companion object {
        const val DECRYPT_MODE = 2

        fun getInstance(name: String): Cipher {
            require(name == "AES/ECB/PKCS5Padding") { name }
            return Cipher()
        }
    }
}
