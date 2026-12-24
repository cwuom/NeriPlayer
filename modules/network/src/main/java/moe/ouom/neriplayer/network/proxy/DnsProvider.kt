package moe.ouom.neriplayer.network.proxy

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class DnsProvider(val title: String, val url: String, internal vararg val bootstrap: String) {
    Cloudflare("Cloudflare", "https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1", "2606:4700:4700::1111"),
    Google("Google", "https://dns.google/dns-query", "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888"),
    AdGuard("AdGuard", "https://dns.adguard-dns.com/dns-query", "94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff"),
    Quad9("Quad9", "https://dns.quad9.net/dns-query", "9.9.9.9", "149.112.112.112", "2620:fe::fe")
}

fun parseDohEndpoint(value: String): HttpUrl? = value.trim().toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
}
