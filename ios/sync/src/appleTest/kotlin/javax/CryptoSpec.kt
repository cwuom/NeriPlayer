@file:Suppress("PackageDirectoryMismatch")

package javax.crypto.spec

class SecretKeySpec(internal val bytes: ByteArray, algorithm: String) {
    init {
        require(algorithm == "AES") { algorithm }
    }
}
