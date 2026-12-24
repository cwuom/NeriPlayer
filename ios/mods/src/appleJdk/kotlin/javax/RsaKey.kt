@file:Suppress("PackageDirectoryMismatch")

package java.security.interfaces

class RSAPublicKey(val modulus: java.math.BigInteger, val publicExponent: java.math.BigInteger, override val encoded: ByteArray) : java.security.PublicKey
