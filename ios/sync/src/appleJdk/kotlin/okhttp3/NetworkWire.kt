@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package okhttp3

import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import okhttp3.wire.neri_wire_receive
import okhttp3.wire.neri_wire_send
import okio.Buffer
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Network.nw_connection_access_establishment_report
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_create
import platform.Network.nw_connection_force_cancel
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_endpoint_get_address
import platform.Network.nw_endpoint_get_hostname
import platform.Network.nw_endpoint_get_port
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_tls
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t
import platform.Network.nw_establishment_report_copy_proxy_endpoint
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_parameters_set_prefer_no_proxy
import platform.Network.nw_parameters_t
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Security.sec_protocol_options_set_tls_server_name
import platform.darwin.dispatch_queue_create

/**
 * 系统 Network 框架上的一条 TCP 或 TLS 连接，证书由系统核对
 *
 * 连上以后能看到真正到了哪个地址，这是系统的 HTTP 接口不肯给的。应用里设的代理和加密解析由系统套用在这里，
 * 走了代理就看不到对面的地址，用没用上要问系统
 */
internal class NetworkWire(private val url: HttpUrl, private val dns: Dns, private val idleMs: Long, private val isDirect: Boolean) : Wire {
    private val condition = NSCondition()
    private val queue = dispatch_queue_create("moe.ouom.neriplayer.wire", null)
    private val received = Buffer()
    private var connection: platform.Network.nw_connection_t = null
    private var isReady = false
    private var isReceiving = false
    private var hasEnded = false
    private var isClosed = false
    private var failure: IOException? = null
    private var address: InetSocketAddress? = null
    private var hasReport = false

    override var proxy: Proxy = Proxy.NO_PROXY
        private set
    override val peer: InetSocketAddress get() = checkNotNull(address) { "not connected" }
    override val handshake: Handshake? = if (url.isHttps) Handshake() else null

    /** 系统自己解析域名时会挑最快的地址；换了解析方式就照给的地址逐个试 */
    override fun open(connectMs: Long) {
        if (dns === Dns.SYSTEM) return connect(url.host, connectMs)
        val addresses = dns.lookup(url.host).ifEmpty { throw UnknownHostException(url.host) }
        addresses.forEachIndexed { index, target ->
            try {
                return connect(target.hostAddress, connectMs)
            } catch (error: ConnectException) {
                if (index == addresses.lastIndex) throw error
                locked { if (isClosed) throw error else failure = null }
            }
        }
    }

    private fun connect(host: String, connectMs: Long) {
        val parameters = if (url.isHttps) nw_parameters_create_secure_tcp(
            { options -> sec_protocol_options_set_tls_server_name(nw_tls_copy_sec_protocol_options(options), url.host) }, {}
        ) else plainTcp()
        nw_parameters_set_prefer_no_proxy(parameters, isDirect)
        val opened = nw_connection_create(nw_endpoint_create_host(host, url.port.toString()), parameters)
        nw_connection_set_queue(opened, queue)
        nw_connection_set_state_changed_handler(opened) { state, error ->
            when (state) {
                nw_connection_state_ready -> locked { isReady = true }
                nw_connection_state_failed, nw_connection_state_waiting -> locked { if (failure == null) failure = explain(error) }
            }
        }
        locked { if (failure == null) connection = opened }
        nw_connection_start(opened)
        try {
            await(connectMs) { isReady }
            nw_connection_access_establishment_report(opened, queue) { report ->
                val used = nw_establishment_report_copy_proxy_endpoint(report)
                locked {
                    if (used != null) proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(nw_endpoint_get_hostname(used)?.toKString().orEmpty(), nw_endpoint_get_port(used).toInt()))
                    hasReport = true
                }
            }
            await(connectMs) { hasReport }
            // “尽量不走代理”在直接连不上时仍会改走代理
            if (isDirect && proxy.type() != Proxy.Type.DIRECT) throw ConnectException("a proxy is in the way")
        } catch (error: IOException) {
            nw_connection_force_cancel(opened)
            throw error
        }
        if (proxy.type() != Proxy.Type.DIRECT) {
            address = InetSocketAddress.createUnresolved(url.host, url.port)
            return
        }
        val remote = nw_path_copy_effective_remote_endpoint(nw_connection_copy_current_path(opened))
        val target = remote?.let(::nw_endpoint_get_address)?.let(InetAddress::fromNative)
        // 看不出连到了哪里就不能放行，后面的检查要靠它
        address = InetSocketAddress(target ?: throw ConnectException("no remote address"), url.port)
    }

    /** 系统用一个特殊的块表示不加密，经过 Kotlin 包装就认不出来了，会照样去做 TLS 握手，所以自己把协议搭出来 */
    private fun plainTcp(): nw_parameters_t = nw_parameters_create().also {
        nw_protocol_stack_set_transport_protocol(nw_parameters_copy_default_protocol_stack(it), nw_tcp_create_options())
    }

    private inline fun <T> locked(block: () -> T): T {
        condition.lock()
        try {
            return block().also { condition.broadcast() }
        } finally {
            condition.unlock()
        }
    }

    /** 等到 [done]，出错或者太久没有动静就抛出 */
    private fun await(limitMs: Long, done: () -> Boolean) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(limitMs / 1000.0)
        condition.lock()
        try {
            while (!done()) {
                failure?.let { throw it }
                if (!condition.waitUntilDate(deadline) && !done()) throw failure ?: SocketTimeoutException("timeout")
            }
        } finally {
            condition.unlock()
        }
    }

    override fun read(target: Buffer): Boolean {
        val asks = locked { (received.size == 0L && !hasEnded && !isReceiving).also { if (it) isReceiving = true } }
        if (asks) receive()
        await(idleMs) { received.size > 0 || hasEnded }
        return locked {
            if (received.size == 0L) return false
            target.writeAll(received)
            true
        }
    }

    /** 随时可能从别的线程关掉，关掉以后再要用就是普通的连接断开 */
    private fun current() = locked { connection ?: throw failure ?: ConnectException("not connected") }

    private fun receive() = neri_wire_receive(current(), MAX_CHUNK) { bytes, size, isComplete, error ->
        val content = bytes?.let { from -> ByteArray(size.toInt()).also { if (it.isNotEmpty()) it.usePinned { into -> platform.posix.memcpy(into.addressOf(0), from, size) } } }
        locked {
            isReceiving = false
            content?.let(received::write)
            if (isComplete || (content == null && error == null)) hasEnded = true
            if (error != null && failure == null) failure = explain(error)
        }
    }

    override fun write(bytes: ByteArray) {
        var sent = false
        val target = current()
        // 内容在这一句里就复制走了，不用一直钉住
        bytes.usePinned {
            neri_wire_send(target, it.addressOf(0), bytes.size.convert()) { error ->
                locked { if (error == null) sent = true else if (failure == null) failure = explain(error) }
            }
        }
        await(idleMs) { sent }
    }

    override fun close() {
        val current = locked {
            isClosed = true
            if (failure == null) failure = ConnectException("connection is closed")
            connection.also { connection = null }
        }
        if (current != null) nw_connection_cancel(current)
    }

    private fun explain(error: nw_error_t): IOException {
        val code = nw_error_get_error_code(error)
        return when (nw_error_get_error_domain(error)) {
            nw_error_domain_tls -> SSLHandshakeException("tls error $code")
            nw_error_domain_dns -> UnknownHostException(url.host)
            else -> ConnectException("connection error $code")
        }
    }

    private companion object {
        const val MAX_CHUNK = 65_536u
    }
}
