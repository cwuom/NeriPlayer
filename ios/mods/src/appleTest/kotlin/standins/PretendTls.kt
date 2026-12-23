@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.net.InetSocketAddress
import javax.net.ssl.SSLHandshakeException
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Handshake
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Wire
import okhttp3.WireFactory
import okhttp3.tls.PretendSocketFactory
import okhttp3.tls.PretendTrust
import okio.Buffer

/** 证书对得上就当握手成功，内容仍是明文。没有换过信任名单的客户端照样走系统真正的 TLS，因此一定握不上 */
fun OkHttpClient.Builder.sslSocketFactory(@Suppress("UNUSED_PARAMETER") factory: PretendSocketFactory, trust: PretendTrust): OkHttpClient.Builder =
    wires { real ->
        WireFactory { url, dns, idleMs, isDirect ->
            if (url.isHttps) PretendWire(real.create(url.newBuilder().scheme("http").build(), dns, idleMs, isDirect), url, trust) else real.create(url, dns, idleMs, isDirect)
        }
    }

private class PretendWire(private val wire: Wire, private val url: HttpUrl, private val trust: PretendTrust) : Wire {
    override val peer: InetSocketAddress get() = wire.peer
    override val handshake: Handshake = Handshake()

    override fun open(connectMs: Long) {
        wire.open(connectMs)
        val certificate = MockWebServer.certificateAt(url.port)
        if (certificate == null || certificate !in trust.certificates || url.host !in certificate.hosts) throw SSLHandshakeException("not trusted")
    }

    override fun read(target: Buffer): Boolean = wire.read(target)
    override fun write(bytes: ByteArray) = wire.write(bytes)
    override fun close() = wire.close()
}
