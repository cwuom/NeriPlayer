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

/**
 * 给客户端挂上请求诊断，[client] 用来区分同一时刻的不同来源。
 * 地址整段由用户填写、路径本身可能就是访问标识时，把 [showPath] 设为 false。
 */
fun OkHttpClient.Builder.logHttpDiagnostics(client: String, showPath: Boolean = true): OkHttpClient.Builder =
    eventListenerFactory { call -> HttpDiagnosticsListener(client, call.request(), showPath) }

/**
 * 每个请求结束时留一行：去向、状态、协议、各阶段耗时和收发字节，失败时附原因。
 * 查询参数只记名称，播放直链和接口签名都在参数值里。
 */
internal class HttpDiagnosticsListener(
    private val client: String,
    private val request: Request,
    private val showPath: Boolean = true,
    private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
) : EventListener() {
    private val startedAtMs = nowMs()

    // 多个地址会同时尝试连接，各自的起点分开记，否则后开始的会盖掉先连上的
    private val connectStartedAtMs = ConcurrentHashMap<Pair<InetSocketAddress, Proxy>, Long>()
    private var dnsStartedAtMs = startedAtMs
    private var tlsStartedAtMs = startedAtMs
    private var handshakeMs: Long? = null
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
        handshakeMs = null
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        handshakeMs = nowMs() - tlsStartedAtMs
    }

    /** 到这里已包含 TLS，扣掉后才是建立 TCP 的耗时；握手耗时用过即清，跳转到明文地址时不会再扣一次 */
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        val attemptStartedAtMs = connectStartedAtMs[inetSocketAddress to proxy] ?: return
        connectMs = nowMs() - attemptStartedAtMs - (handshakeMs ?: 0L)
        tlsMs = handshakeMs ?: -1L
        handshakeMs = null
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
        append('[').append(client).append("] ").append(request.method).append(' ').append(request.url.forDiagnostics(showPath))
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

/** 公开平台的接口路径不含个人信息，可以完整保留 */
private val PUBLIC_PLATFORM_HOSTS = listOf(
    "163.com", "126.net", "bilibili.com", "bilivideo.com", "bilivideo.cn", "hdslb.com", "akamaized.net",
    "youtube.com", "googlevideo.com", "ytimg.com", "googleapis.com", "ggpht.com", "qq.com", "kugou.com", "lrclib.net"
)

// 方法名或文件名，例如 getAlbumList2.view、ws；访问标识通常带数字且没有扩展名
private val endpointName = Regex("""[A-Za-z_-]{1,40}|[\w-]{1,40}\.[A-Za-z0-9]{1,8}""")

/**
 * 去掉账号和参数值，只留下能认出接口的部分。自建服务器、网盘和私有仓库的路径可能带目录名或访问标识，
 * 只保留最后一段里像方法名或文件名的内容。
 */
internal fun HttpUrl.forDiagnostics(showPath: Boolean = true): String = buildString {
    append(scheme).append("://").append(host)
    if (port != HttpUrl.defaultPort(scheme)) append(':').append(port)
    append(describePath(showPath))
    if (querySize > 0) append("?").append(queryParameterNames.joinToString(","))
}

private fun HttpUrl.describePath(showPath: Boolean): String {
    val segments = pathSegments.filter(String::isNotEmpty)
    if (segments.isEmpty()) return "/"
    if (!showPath) return "/…"
    if (PUBLIC_PLATFORM_HOSTS.any { host == it || host.endsWith(".$it") }) {
        return segments.joinToString("") { segment ->
            if (segment.length > MAX_VISIBLE_SEGMENT) "/<${segment.length} chars>" else "/$segment"
        }
    }
    val endpoint = segments.last().takeIf(endpointName::matches) ?: "…"
    return if (segments.size == 1) "/$endpoint" else "/…/$endpoint"
}
