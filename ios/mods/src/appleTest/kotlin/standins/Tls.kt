@file:Suppress("PackageDirectoryMismatch")

package okhttp3.tls

/* 扮演证书的替身：名字和用法与 okhttp-tls 相同，里面没有真的加密，见 PretendTls */

class PretendCertificate(val hosts: Set<String>)

class HeldCertificate private constructor(val certificate: PretendCertificate) {
    class Builder {
        private val hosts = HashSet<String>()
        fun addSubjectAlternativeName(name: String): Builder = apply { hosts += name }
        fun build(): HeldCertificate = HeldCertificate(PretendCertificate(hosts))
    }
}

class PretendTrust(val certificates: Set<PretendCertificate>)
class PretendSocketFactory(val certificate: PretendCertificate?)

class HandshakeCertificates private constructor(private val own: PretendCertificate?, val trustManager: PretendTrust) {
    fun sslSocketFactory() = PretendSocketFactory(own)

    class Builder {
        private var own: PretendCertificate? = null
        private val trusted = HashSet<PretendCertificate>()
        fun heldCertificate(certificate: HeldCertificate): Builder = apply { own = certificate.certificate }
        fun addTrustedCertificate(certificate: PretendCertificate): Builder = apply { trusted += certificate }
        fun build(): HandshakeCertificates = HandshakeCertificates(own, PretendTrust(trusted))
    }
}
