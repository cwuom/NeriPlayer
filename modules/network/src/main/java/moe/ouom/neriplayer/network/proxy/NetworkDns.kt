package moe.ouom.neriplayer.network.proxy

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.logHttpDiagnostics
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

object NetworkDns : Dns {
    private const val TAG = "NERI-NetworkDns"

    @Volatile
    private var resolver: Dns = Dns.SYSTEM

    internal val usesDnsOverHttps: Boolean get() = resolver !== Dns.SYSTEM

    private val transport by lazy {
        // DNS requests run on a separate dispatcher and never inherit media authentication
        OkHttpClient.Builder()
            .logHttpDiagnostics("doh", showPath = false)
            .proxySelector(DynamicProxySelector)
            .followRedirects(false)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun configure(url: HttpUrl?) {
        configure(url) { endpoint ->
            transport.connectionPool.evictAll()
            buildDohResolver(endpoint, transport)
        }
        NPLogger.i(TAG, "DNS resolver configured: ${url?.let { "doh host=${it.host}" } ?: "system"}")
    }

    /** 每次配置都换一份空缓存，旧解析器或旧代理下得到的地址不会带到新配置 */
    internal fun configure(url: HttpUrl?, buildResolver: (HttpUrl) -> Dns) {
        resolver = url?.let { CachingDns(buildResolver(it)) } ?: Dns.SYSTEM
    }

    override fun lookup(hostname: String): List<InetAddress> {
        return resolverFor(hostname, Dns.SYSTEM, resolver).lookup(hostname)
    }
}

internal fun resolverFor(hostname: String, systemDns: Dns, encryptedDns: Dns): Dns {
    val host = hostname.trimEnd('.')
    // a proxy must be reachable before it can relay an encrypted DNS request
    val local = '.' !in host || host.endsWith(".local", true) || host.endsWith(".lan", true) ||
        host.endsWith(".localhost", true) || host.endsWith(".home.arpa", true) ||
        DynamicProxySelector.isProxyHost(host)
    return if (local) systemDns else encryptedDns
}

internal fun buildDohResolver(url: HttpUrl, transport: OkHttpClient): Dns {
    val preset = DnsProvider.entries.firstOrNull { it.url == url.toString() }
    val bootstrap = preset?.bootstrap?.map(InetAddress::getByName)
    // resolve the proxy and custom resolver host without recursively querying the active resolver
    val bootstrapDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            if (hostname.equals(url.host, ignoreCase = true) && bootstrap != null) bootstrap
            else Dns.SYSTEM.lookup(hostname)
    }
    return DnsOverHttps.Builder()
        .client(transport)
        .url(url)
        .systemDns(bootstrapDns)
        .post(true)
        .build()
}

private const val DNS_CACHE_TTL_NANOS = 60_000_000_000L
private const val DNS_CACHE_MAX_ENTRIES = 64

/**
 * DnsOverHttps 本身不缓存，每条新连接都要多一次 DoH 往返；按主机缓存成功结果，
 * 失败不缓存以免把一次网络抖动固定成解析失败
 */
internal class CachingDns(
    private val delegate: Dns,
    private val ttlNanos: Long = DNS_CACHE_TTL_NANOS,
    private val maxEntries: Int = DNS_CACHE_MAX_ENTRIES,
    private val nanoTime: () -> Long = System::nanoTime
) : Dns {
    private class Entry(val addresses: List<InetAddress>, val resolvedAtNanos: Long)

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    override fun lookup(hostname: String): List<InetAddress> {
        synchronized(entries) {
            val cached = entries[hostname]
            if (cached != null && nanoTime() - cached.resolvedAtNanos < ttlNanos) return cached.addresses
        }
        val addresses = delegate.lookup(hostname).toList()
        if (addresses.isNotEmpty()) {
            synchronized(entries) { entries[hostname] = Entry(addresses, nanoTime()) }
        }
        return addresses
    }
}
