@file:Suppress("PackageDirectoryMismatch")

package javax.net.ssl

/** 证书不对或者握手没谈成 */
class SSLHandshakeException(message: String) : java.io.IOException(message)
