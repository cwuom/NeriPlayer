@file:Suppress("PackageDirectoryMismatch")

package javax.net.ssl

open class SSLException(message: String) : java.io.IOException(message)

/** 证书不对或者握手没谈成 */
class SSLHandshakeException(message: String) : SSLException(message)
