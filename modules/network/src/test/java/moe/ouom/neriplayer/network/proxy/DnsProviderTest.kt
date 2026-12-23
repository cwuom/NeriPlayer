package moe.ouom.neriplayer.network.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DnsProviderTest {
    @Test
    fun `only HTTPS resolvers without embedded credentials or fragments are accepted`() {
        for (value in listOf("http://resolver.example", "https://user@resolver.example/dns-query", "invalid",
            "https://resolver.example/dns-query#extra")) assertNull(value, parseDohEndpoint(value))
        for (provider in DnsProvider.entries) assertEquals(provider.url, parseDohEndpoint(provider.url).toString())
    }
}
