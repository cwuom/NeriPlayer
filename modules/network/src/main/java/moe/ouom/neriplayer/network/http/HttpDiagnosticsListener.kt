package moe.ouom.neriplayer.network.http

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.describeCauseChain
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/** 给客户端挂上请求诊断，[client] 用来区分同一时刻的不同来源 */
fun OkHttpClient.Builder.logHttpDiagnostics(client: String): OkHttpClient.Builder =
    eventListenerFactory { call -> HttpDiagnosticsListener(client, call.request()) }

/**
 * 每个请求结束时留一行：去向、状态、协议、各阶段耗时和收发字节，失败时附原因。
 * 查询参数只记名称，播放直链和接口签名都在参数值里。
 */
internal class HttpDiagnosticsListener(
    private val client: String,
    private val request: Request,
    private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
) : EventListener() {
    private val startedAtMs = nowMs()

    // 多个地址会同时尝试连接，各自的起点分开记，否则后开始的会盖掉先连上的
    private val connectStartedAtMs = ConcurrentHashMap<Pair<InetSocketAddress, Proxy>, Long>()
    private var dnsStartedAtMs = startedAtMs
    private var tlsStartedAtMs = startedAtMs
    private var dnsMs = -1L
    private var connectMs = -1L
    private var tlsMs = -1L
    private var headersMs = -1L
    private var sentBytes = 0L
    private var receivedBytes = 0L
    private var exchanges = 0
    @Volatile private var openedConnection = false
    private var route = "none"
    private var responseCode: Int? = null
    private var contentType: String? = null
    private var lastHost = request.url.host
    @Volatile private var connectFailure: String? = null

    override fun dnsStart(call: Call, domainName: String) {
        dnsStartedAtMs = nowMs()
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        dnsMs = nowMs() - dnsStartedAtMs
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        openedConnection = true
        connectStartedAtMs[inetSocketAddress to proxy] = nowMs()
    }

    // 只有先连上的地址才会进入 TLS，逐个进行，不存在并发
    override fun secureConnectStart(call: Call) {
        tlsStartedAtMs = nowMs()
        tlsMs = -1L
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        tlsMs = nowMs() - tlsStartedAtMs
    }

    /** 到这里已包含 TLS，扣掉后才是建立 TCP 的耗时 */
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        val attemptStartedAtMs = connectStartedAtMs[inetSocketAddress to proxy] ?: return
        connectMs = nowMs() - attemptStartedAtMs - tlsMs.coerceAtLeast(0L)
    }

    // 换地址重试成功后调用整体仍算成功，失败过的地址只在这里看得到
    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException
    ) {
        connectFailure = "${inetSocketAddress.address?.hostAddress} via ${proxy.type()}: ${ioe.javaClass.simpleName}"
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        val target = connection.route()
        route = "${target.socketAddress.address?.hostAddress}/${target.proxy.type()}/${connection.protocol()}"
    }

    override fun requestHeadersStart(call: Call) {
        exchanges += 1
    }

    override fun requestBodyEnd(call: Call, byteCount: Long) {
        sentBytes += byteCount
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        headersMs = nowMs() - startedAtMs
        responseCode = response.code
        contentType = response.header("Content-Type")?.substringBefore(';')
        lastHost = response.request.url.host
    }

    override fun responseBodyEnd(call: Call, byteCount: Long) {
        receivedBytes += byteCount
    }

    override fun callEnd(call: Call) {
        val totalMs = nowMs() - startedAtMs
        val code = responseCode
        when {
            code != null && code >= 400 -> NPLogger.w(TAG, summary(totalMs))
            // 滚动列表会带出大量封面请求，正常且够快的没有排查价值
            contentType?.startsWith("image/") == true && totalMs < SLOW_IMAGE_MS -> Unit
            else -> NPLogger.d(TAG, summary(totalMs))
        }
    }

    override fun callFailed(call: Call, ioe: IOException) {
        val line = "${summary(nowMs() - startedAtMs)}, error=${ioe.describeCauseChain()}"
        if (call.isCanceled()) NPLogger.d(TAG, "canceled $line") else NPLogger.w(TAG, line)
    }

    internal fun summary(totalMs: Long): String = buildString {
        append('[').append(client).append("] ").append(request.method).append(' ').append(request.url.forDiagnostics())
        append(" -> ").append(responseCode ?: "no response")
        contentType?.let { append(' ').append(it) }
        append(", route=").append(route)
        if (lastHost != request.url.host) append(", redirectedTo=").append(lastHost)
        if (exchanges > 1) append(", exchanges=").append(exchanges)
        append(", reused=").append(!openedConnection)
        if (dnsMs >= 0) append(", dnsMs=").append(dnsMs)
        if (connectMs >= 0) append(", connectMs=").append(connectMs)
        if (tlsMs >= 0) append(", tlsMs=").append(tlsMs)
        if (headersMs >= 0) append(", headersMs=").append(headersMs)
        append(", totalMs=").append(totalMs)
        append(", sent=").append(sentBytes).append(", received=").append(receivedBytes)
        request.header("Range")?.let { append(", range=").append(it) }
        connectFailure?.let { append(", connectFailed=").append(it) }
    }

    private companion object {
        const val TAG = "NERI-Http"
        const val SLOW_IMAGE_MS = 3_000L
    }
}

private const val MAX_VISIBLE_SEGMENT = 48

/** 去掉账号、参数值和疑似签名的长路径段，只留下能认出接口的部分 */
internal fun HttpUrl.forDiagnostics(): String = buildString {
    append(scheme).append("://").append(host)
    if (port != HttpUrl.defaultPort(scheme)) append(':').append(port)
    pathSegments.forEach { segment ->
        append('/').append(if (segment.length > MAX_VISIBLE_SEGMENT) "<${segment.length} chars>" else segment)
    }
    if (querySize > 0) append("?").append(queryParameterNames.joinToString(","))
}
