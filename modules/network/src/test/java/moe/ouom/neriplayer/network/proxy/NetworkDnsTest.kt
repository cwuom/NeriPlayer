package moe.ouom.neriplayer.network.proxy

import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.ByteBuffer
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.OkHttp
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NetworkDnsTest {
    @Test
    fun `only HTTPS resolvers without embedded credentials or fragments are accepted`() {
        for (value in listOf("http://resolver.example", "https://user@resolver.example/dns-query", "invalid",
            "https://resolver.example/dns-query#extra")) assertNull(value, parseDohEndpoint(value))
        for (provider in DnsProvider.entries) assertEquals(provider.url, parseDohEndpoint(provider.url).toString())
    }

    @Test
    fun `custom resolver receives wire format queries and supplies the target address`() {
        OkHttp.initialize(RuntimeEnvironment.getApplication())
        val endpoint = requireNotNull(parseDohEndpoint("https://resolver.example/custom"))
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(endpoint, request.url)
            assertEquals("POST", request.method)
            val requestBody = requireNotNull(request.body)
            assertEquals("application/dns-message", requestBody.contentType().toString())
            val buffer = Buffer()
            requestBody.writeTo(buffer)
            val question = buffer.readByteArray()
            val answer = answerFor(question)
            Response.Builder().request(request).protocol(Protocol.HTTP_2).code(200).message("OK")
                .body(answer.toResponseBody("application/dns-message".toMediaType())).build()
        }.build()
        try {
            val records = buildDohResolver(endpoint, transport).lookup("music.youtube.com")
            assertEquals(listOf(InetAddress.getByAddress(byteArrayOf(10, 20, 30, 40))), records)
        } finally {
            transport.dispatcher.executorService.shutdown()
            transport.connectionPool.evictAll()
        }
    }

    @Test
    fun `encrypted answers are reused per host until the TTL expires`() {
        var now = 0L
        val upstream = CountingDns()
        val dns = CachingDns(upstream, ttlNanos = 1_000L, nanoTime = { now })

        assertEquals(listOf(upstream.address), dns.lookup("music.example"))
        now = 999L
        assertEquals(listOf(upstream.address), dns.lookup("music.example"))
        assertEquals(listOf("music.example"), upstream.queries)

        dns.lookup("cdn.example")
        now = 1_000L
        dns.lookup("music.example")
        assertEquals(listOf("music.example", "cdn.example", "music.example"), upstream.queries)
    }

    @Test
    fun `failed lookups are not cached`() {
        val upstream = CountingDns().apply { failure = UnknownHostException("offline") }
        val dns = CachingDns(upstream, nanoTime = { 0L })

        assertThrows(UnknownHostException::class.java) { dns.lookup("music.example") }
        upstream.failure = null
        assertEquals(listOf(upstream.address), dns.lookup("music.example"))
        dns.lookup("music.example")

        assertEquals(listOf("music.example", "music.example"), upstream.queries)
    }

    @Test
    fun `the cache keeps only the most recently used hosts`() {
        val upstream = CountingDns()
        val dns = CachingDns(upstream, maxEntries = 2, nanoTime = { 0L })

        for (host in listOf("a.example", "b.example", "a.example", "c.example", "a.example", "b.example")) {
            dns.lookup(host)
        }

        assertEquals(listOf("a.example", "b.example", "c.example", "b.example"), upstream.queries)
    }

    @Test
    fun `configuring a resolver starts from an empty cache`() {
        val endpoint = requireNotNull(parseDohEndpoint(DnsProvider.Cloudflare.url))
        val upstream = CountingDns()
        try {
            NetworkDns.configure(endpoint) { upstream }
            NetworkDns.lookup("music.example.com")
            NetworkDns.lookup("music.example.com")
            assertEquals(1, upstream.queries.size)

            NetworkDns.configure(endpoint) { upstream }
            NetworkDns.lookup("music.example.com")
            assertEquals(2, upstream.queries.size)
        } finally {
            NetworkDns.configure(null)
        }
    }

    private class CountingDns : Dns {
        val address: InetAddress = InetAddress.getByAddress(byteArrayOf(10, 20, 30, 40))
        val queries = mutableListOf<String>()
        var failure: UnknownHostException? = null

        override fun lookup(hostname: String): List<InetAddress> {
            queries += hostname
            failure?.let { throw it }
            return listOf(address)
        }
    }

    private fun answerFor(question: ByteArray): ByteArray {
        val type = ByteBuffer.wrap(question).getShort(question.size - 4).toInt()
        val header = question.copyOf()
        header[2] = 0x81.toByte()
        header[3] = 0x80.toByte()
        if (type != 1) return header
        header[7] = 1
        // compressed name, A record, Internet class, 60 second TTL, four address bytes
        return header + byteArrayOf(0xc0.toByte(), 0x0c, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 10, 20, 30, 40)
    }
}
