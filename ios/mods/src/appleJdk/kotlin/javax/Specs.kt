@file:Suppress("PackageDirectoryMismatch")

package javax.crypto.spec

interface AlgorithmParameterSpec
class IvParameterSpec(val iv: ByteArray) : AlgorithmParameterSpec
class GCMParameterSpec(val tLen: Int, val iv: ByteArray) : AlgorithmParameterSpec
class SecretKeySpec(override val encoded: ByteArray, @Suppress("unused") val algorithm: String) : java.security.Key
