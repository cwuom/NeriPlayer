package moe.ouom.neriplayer.network.proxy

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.util/DynamicProxySelector
 * Updated: 2026/3/23
 */


import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.common.logging.NPLogger

object DynamicProxySelector : ProxySelector() {
    private const val TAG = "NERI-ProxySelector"

    // null follows Android, NO_PROXY connects directly, and a concrete proxy overrides Android
    @Volatile
    var overrideProxy: Proxy? = Proxy.NO_PROXY
        set(value) {
            val previous = field
            field = value
            if (value != previous) {
                NPLogger.i(TAG, "Proxy route changed: ${previous ?: "follow system"} -> ${value ?: "follow system"}")
            }
        }

    private val systemProxyHosts = ConcurrentHashMap.newKeySet<String>()

    internal fun isProxyHost(hostname: String): Boolean {
        val host = hostname.trimEnd('.').lowercase(Locale.ROOT)
        val custom = (overrideProxy?.address() as? InetSocketAddress)?.hostString
        return host.equals(custom?.trimEnd('.'), ignoreCase = true) || host in systemProxyHosts
    }

    private fun systemDefault(): ProxySelector? {
        val current = getDefault()
        return if (current === this) null else current
    }

    override fun select(uri: URI?): List<Proxy> {
        if (uri == null) return listOf(Proxy.NO_PROXY)
        overrideProxy?.let { return listOf(it) }
        val proxies = systemDefault()?.select(uri).takeUnless { it.isNullOrEmpty() } ?: return listOf(Proxy.NO_PROXY)
        for (proxy in proxies) {
            val address = proxy.address() as? InetSocketAddress ?: continue
            val added = systemProxyHosts.add(address.hostString.trimEnd('.').lowercase(Locale.ROOT))
            if (added) NPLogger.i(TAG, "System proxy in use: ${proxy.type()} ${address.hostString}:${address.port}")
        }
        return proxies
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        if (overrideProxy == null) systemDefault()?.connectFailed(uri, sa, ioe)
    }
}

