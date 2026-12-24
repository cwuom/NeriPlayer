@file:Suppress("PackageDirectoryMismatch")

package java.security

open class GeneralSecurityException(message: String) : Exception(message)
class InvalidKeyException(message: String) : GeneralSecurityException(message)

interface Key {
    val encoded: ByteArray
}

interface PublicKey : Key

/** 只认 X.509 格式的 RSA 公钥 */
class KeyFactory private constructor() {
    fun generatePublic(specification: java.security.spec.X509EncodedKeySpec): PublicKey {
        try {
            val outer = Der(Der(specification.encoded).read(SEQUENCE))
            outer.read(SEQUENCE)
            val bits = outer.read(BIT_STRING)
            val numbers = Der(Der(bits.copyOfRange(1, bits.size)).read(SEQUENCE))
            return java.security.interfaces.RSAPublicKey(
                java.math.BigInteger(1, numbers.read(INTEGER)), java.math.BigInteger(1, numbers.read(INTEGER)), specification.encoded
            )
        } catch (_: IndexOutOfBoundsException) {
            throw InvalidKeyException("invalid key format")
        }
    }

    private class Der(private val bytes: ByteArray) {
        private var at = 0

        fun read(tag: Int): ByteArray {
            if (bytes[at++].toInt() != tag) throw InvalidKeyException("invalid key format")
            var size = bytes[at++].toInt() and 0xff
            if (size >= 0x80) {
                val count = size and 0x7f
                if (count > 3) throw InvalidKeyException("invalid key format")
                size = 0
                repeat(count) { size = (size shl 8) or (bytes[at++].toInt() and 0xff) }
            }
            if (size > bytes.size - at) throw InvalidKeyException("invalid key format")
            return bytes.copyOfRange(at, at + size).also { at += size }
        }
    }

    companion object {
        private const val SEQUENCE = 0x30
        private const val BIT_STRING = 3
        private const val INTEGER = 2

        fun getInstance(name: String): KeyFactory = if (name == "RSA") KeyFactory() else throw NoSuchAlgorithmException(name)
    }
}
