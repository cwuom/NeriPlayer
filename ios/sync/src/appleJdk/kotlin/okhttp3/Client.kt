@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package okhttp3

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import moe.ouom.neriplayer.kmp.jdk.synchronized
import moe.ouom.neriplayer.engine.network.RoutedSession
import moe.ouom.neriplayer.engine.network.SessionRoute
import moe.ouom.neriplayer.kmp.jdk.toByteArray
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import platform.Foundation.NSCondition
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorServerCertificateHasBadDate
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateNotYetValid
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSHTTPCookieAcceptPolicy
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.create
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time
import platform.posix.memcpy

/** 最大的是模组的安装包，32 MB。多收一点让上层报“太大”，再多就直接断开 */
private const val MAX_BODY_BYTES = 33L * 1024 * 1024
private const val MAX_REDIRECTS = 20
private const val DEFAULT_IDLE_MS = 60_000L
private const val DEFAULT_CONNECT_MS = 10_000L

/** [callMs] 限制整个请求，0 表示不限；[idleMs] 是多久没有任何数据往来才放弃，慢网络传大文件不会被它掐断 */
internal data class ClientSettings(
    val callMs: Long = 0L,
    val idleMs: Long = DEFAULT_IDLE_MS,
    val connectMs: Long = DEFAULT_CONNECT_MS,
    val followsRedirects: Boolean = true,
    /** 只管长连接：隔多久问一次对面还在不在，0 表示不问 */
    val pingMs: Long = 0L,
    /** 局域网里直接连，不走系统代理；正文不等收全，边收边读 */
    val isDirect: Boolean = false,
    val interceptors: List<Interceptor> = emptyList(),
    val networkInterceptors: List<Interceptor> = emptyList(),
    val cookies: CookieJar = CookieJar.NO_COOKIES,
    val dns: Dns = Dns.SYSTEM,
    val dispatcher: Dispatcher = Dispatcher(),
    val pool: ConnectionPool = ConnectionPool(),
    /** 闲置的连接断开时换一条再发。会改动数据的请求不能重发 */
    val retries: Boolean = true,
    val events: EventListener = EventListener.NONE,
    val wires: WireFactory = WireFactory(::NetworkWire)
) {
    /** 系统网络栈不给看连到了哪个地址，也不让换解析方式。要用到这些的客户端自己走套接字 */
    val usesSockets: Boolean get() = networkInterceptors.isNotEmpty() || dns !== Dns.SYSTEM || cookies !== CookieJar.NO_COOKIES
}

class OkHttpClient internal constructor(internal val settings: ClientSettings) {
    constructor() : this(ClientSettings())

    fun newCall(request: Request): Call = Call(settings, request)
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket = openWebSocket(newCall(request), listener, settings)
    fun newBuilder(): Builder = Builder(settings)

    class Builder internal constructor(private var settings: ClientSettings) {
        private val interceptors = settings.interceptors.toMutableList()
        private val networkInterceptors = settings.networkInterceptors.toMutableList()

        constructor() : this(ClientSettings())

        private inline fun change(update: ClientSettings.() -> ClientSettings): Builder = apply { settings = settings.update() }

        fun callTimeout(amount: Long, unit: TimeUnit): Builder = change { copy(callMs = unit.toMillis(amount)) }
        fun connectTimeout(amount: Long, unit: TimeUnit): Builder = change { copy(connectMs = unit.toMillis(amount).takeIf { it > 0 } ?: DEFAULT_CONNECT_MS) }
        fun readTimeout(amount: Long, unit: TimeUnit): Builder = change { copy(idleMs = unit.toMillis(amount).takeIf { it > 0 } ?: DEFAULT_IDLE_MS) }
        fun writeTimeout(@Suppress("UNUSED_PARAMETER") amount: Long, @Suppress("UNUSED_PARAMETER") unit: TimeUnit): Builder = this
        fun pingInterval(amount: Long, unit: TimeUnit): Builder = change { copy(pingMs = unit.toMillis(amount)) }
        fun followRedirects(follow: Boolean): Builder = change { copy(followsRedirects = follow) }
        fun followSslRedirects(@Suppress("UNUSED_PARAMETER") follow: Boolean): Builder = this
        fun proxy(proxy: java.net.Proxy): Builder = change {
            require(proxy.type() == java.net.Proxy.Type.DIRECT) { "the proxy comes from the system settings" }
            copy(isDirect = true)
        }
        fun interceptors(): MutableList<Interceptor> = interceptors
        fun networkInterceptors(): MutableList<Interceptor> = networkInterceptors
        fun addInterceptor(interceptor: Interceptor): Builder = apply { interceptors += interceptor }
        fun addNetworkInterceptor(interceptor: Interceptor): Builder = apply { networkInterceptors += interceptor }
        fun cookieJar(jar: CookieJar): Builder = change { copy(cookies = jar) }
        fun dns(dns: Dns): Builder = change { copy(dns = dns) }
        fun connectionPool(pool: ConnectionPool): Builder = change { copy(pool = pool) }
        /** 系统的网络库自己会重发，要不重发还得加上网络拦截器，改走自己的套接字 */
        fun retryOnConnectionFailure(retry: Boolean): Builder = change { copy(retries = retry) }
        fun dispatcher(dispatcher: Dispatcher): Builder = change { copy(dispatcher = dispatcher) }
        fun eventListener(listener: EventListener): Builder = change { copy(events = listener) }
        /** 从来不缓存 */
        fun cache(@Suppress("UNUSED_PARAMETER") cache: Nothing?): Builder = this
        /** 换掉或包住底下的连接，测试用它扮演有证书的服务器 */
        fun wires(wrap: (WireFactory) -> WireFactory): Builder = change { copy(wires = wrap(wires), pool = ConnectionPool()) }
        fun build(): OkHttpClient = OkHttpClient(settings.copy(interceptors = interceptors.toList(), networkInterceptors = networkInterceptors.toList()))
    }
}

class Call internal constructor(private val client: ClientSettings, internal val request: Request) {
    private val timeout = CallTimeout()
    /** 正在进行的那一段，取消和超时都从别的线程掐断。正文读完之前一直算在进行 */
    private var active: (() -> Unit)? = null

    @Volatile private var cancelled = false
    @Volatile private var expired = false

    fun timeout(): CallTimeout = timeout
    fun isCanceled(): Boolean = cancelled

    fun cancel() {
        cancelled = true
        abort()
    }

    private fun abort() = synchronized(this) { active }?.invoke()

    /** 换成新的一段；已经取消或超时的当场掐断 */
    internal fun attach(stop: () -> Unit) {
        synchronized(this) { active = stop }
        if (cancelled || expired) stop()
    }

    /** 连接断开的原因可能是超时或取消，换成调用方认得的错误 */
    internal fun explain(error: IOException): IOException = when {
        expired -> java.net.SocketTimeoutException("timeout")
        cancelled -> IOException("Canceled")
        else -> error
    }

    fun execute(): Response {
        limitTime()
        return if (client.usesSockets) SocketExchange(client, this).run(request) else InterceptorChain(client.interceptors, request, null, ::transfer).proceed(request)
    }

    private fun transfer(request: Request): Response {
        val condition = NSCondition()
        var outcome: Result<Response>? = null
        send(request, 0) { result ->
            condition.lock()
            outcome = result
            condition.signal()
            condition.unlock()
        }
        condition.lock()
        while (outcome == null) condition.wait()
        condition.unlock()
        return outcome!!.inTime().getOrThrow()
    }

    fun enqueue(callback: Callback) {
        if (!client.usesSockets && client.interceptors.isEmpty()) {
            limitTime()
            return send(request, 0) { result ->
                val report = { result.inTime().fold({ callback.onResponse(this, it) }, { callback.onFailure(this, it as IOException) }) }
                // 直连时正文还在路上，这里是收数据的那条队列，在里面读正文会等死自己
                if (client.isDirect) dispatch_async(dispatch_get_global_queue(0, 0u), report) else report()
            }
        }
        client.dispatcher.enqueue(request.url.host) {
            runCatching(::execute).fold(
                { callback.onResponse(this, it) },
                { callback.onFailure(this, it as? IOException ?: IOException(it.message ?: "request failed", it)) }
            )
        }
    }

    /** 超时是用取消来实现的，换回调用方认得的错误 */
    private fun Result<Response>.inTime(): Result<Response> = if (expired && isFailure) Result.failure(java.net.SocketTimeoutException("timeout")) else this

    private fun limitTime() {
        val budget = timeout.milliseconds.takeIf { it > 0 } ?: client.callMs
        if (budget <= 0) return
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, budget * NSEC_PER_MSEC.toLong()), dispatch_get_global_queue(0, 0u)) {
            expired = true
            abort()
        }
    }

    private fun send(request: Request, redirects: Int, finish: (Result<Response>) -> Unit) {
        val native = request.toNative(client.idleMs) ?: return finish(Result.failure(IOException("invalid url")))
        // 系统的网络栈不报细节，交给它就当发完了
        client.events.requestHeadersEnd(this, request)
        var task: NSURLSessionTask? = null
        (if (client.isDirect) Transport.direct else Transport.shared).start(native, onStarted = { started -> task = started; attach(started::cancel) }) { result ->
            // 没连上、发到一半断开的，只算真正发出去的
            if (request.body != null) client.events.requestBodyEnd(this, task?.countOfBytesSent ?: 0L)
            val reply = result.getOrElse {
                // 收到一半断了，已经收下的也用掉了流量
                val received = if (client.isDirect) 0L else task?.countOfBytesReceived ?: 0L
                if (received > 0L) client.events.responseBodyEnd(this, received)
                return@start finish(Result.failure(it))
            }
            if (!client.isDirect) client.events.responseBodyEnd(this, reply.length)
            val headers = Headers(reply.headers.toList())
            val response = Response(request, reply.code, "", headers, ResponseBody(reply.body, reply.length, headers["Content-Type"]))
            val next = if (client.followsRedirects && redirects < MAX_REDIRECTS) redirect(request, response) else null
            if (next == null) return@start finish(Result.success(response))
            response.close()
            send(next, redirects + 1, finish)
        }
    }
}

/** 换了服务器就不带登录信息；会改写数据的请求只跟随 307 和 308，和 OkHttp 一致 */
internal fun redirect(request: Request, response: Response): Request? {
    if (response.code !in setOf(300, 301, 302, 303, 307, 308)) return null
    val target = response.header("Location")?.let(request.url::resolve) ?: return null
    val keepsMethod = response.code == 307 || response.code == 308 || request.method in setOf("GET", "HEAD", "PROPFIND")
    val sameServer = target.scheme == request.url.scheme && target.host == request.url.host && target.port == request.url.port
    val builder = request.newBuilder().url(target)
    if (!keepsMethod) builder.method("GET", null)
    if (!sameServer) builder.removeHeader("Authorization")
    return builder.build()
}

private fun Request.toNative(idleMs: Long): NSURLRequest? {
    val address = NSURL.URLWithString(url.newBuilder().fragment(null).build().toString()) ?: return null
    return NSMutableURLRequest.requestWithURL(address).apply {
        setHTTPMethod(method)
        setTimeoutInterval(idleMs / 1000.0)
        headers.pairs.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
        body?.let { body ->
            body.contentType?.let { setValue(it.toString(), forHTTPHeaderField = "Content-Type") }
            setHTTPBody(if (body.bytes.isEmpty()) NSData() else body.bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = body.bytes.size.convert()) })
        }
    }
}

private class Reply(val code: Int, val headers: Map<String, String>, val body: BufferedSource, val length: Long)

/** 边收边读的正文。读得慢时先让系统停一停，内存里最多攒一两兆 */
private class StreamedBody(private val task: NSURLSessionTask) : Source {
    private val condition = NSCondition()
    private val arrived = Buffer()
    private var ended = false
    private var paused = false
    private var failure: IOException? = null

    fun append(bytes: ByteArray) = locked {
        arrived.write(bytes)
        if (!paused && arrived.size > HIGH_WATER) {
            paused = true
            task.suspend()
        }
        condition.signal()
    }

    fun end(error: IOException?) = locked {
        ended = true
        failure = error
        condition.signal()
    }

    override fun read(sink: Buffer, byteCount: Long): Long = locked {
        while (arrived.size == 0L && !ended) condition.wait()
        val count = arrived.read(sink, byteCount)
        if (paused && arrived.size < LOW_WATER) {
            paused = false
            task.resume()
        }
        if (count < 0) failure?.let { throw it }
        count
    }

    override fun timeout(): Timeout = Timeout.NONE
    override fun close() = task.cancel()

    private inline fun <T> locked(block: () -> T): T {
        condition.lock()
        try { return block() } finally { condition.unlock() }
    }

    private companion object {
        const val HIGH_WATER = 1L shl 20
        const val LOW_WATER = 256L shl 10
    }
}

/** 系统网络栈的薄封装：不存 Cookie 和缓存，不自动跳转，收到多少正文自己数着 */
private class Transport(private val isDirect: Boolean) {
    private class Exchange(val finish: (Result<Reply>) -> Unit) {
        var response: NSHTTPURLResponse? = null
        val body = ByteArrayOutputStream()
        var streamed: StreamedBody? = null
        var oversized = false
    }

    private val exchanges = HashMap<NSURLSessionTask, Exchange>()

    private val delegate = object : NSObject(), NSURLSessionDataDelegateProtocol {
        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, willPerformHTTPRedirection: NSHTTPURLResponse, newRequest: NSURLRequest, completionHandler: (NSURLRequest?) -> Unit) =
            completionHandler(null)

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveResponse: NSURLResponse, completionHandler: (NSURLSessionResponseDisposition) -> Unit) {
            val exchange = find(dataTask)
            val response = didReceiveResponse as? NSHTTPURLResponse
            exchange?.response = response
            if (isDirect && exchange != null && response != null) {
                val body = StreamedBody(dataTask).also { exchange.streamed = it }
                exchange.finish(Result.success(Reply(response.statusCode.toInt(), response.headers(), body.buffer(), response.expectedContentLength)))
            }
            completionHandler(NSURLSessionResponseAllow)
        }

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
            val exchange = find(dataTask) ?: return
            exchange.streamed?.let { return it.append(didReceiveData.toByteArray()) }
            val size = didReceiveData.length.toInt()
            if (size > 0 && !exchange.oversized) {
                val chunk = ByteArray(size)
                chunk.usePinned { memcpy(it.addressOf(0), didReceiveData.bytes, didReceiveData.length) }
                exchange.body.write(chunk)
            }
            if (exchange.body.size() > MAX_BODY_BYTES) {
                exchange.oversized = true
                dataTask.cancel()
            }
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            val exchange = synchronized(exchanges) { exchanges.remove(task) } ?: return
            exchange.streamed?.let { return it.end(didCompleteWithError?.let(::networkFailure)) }
            val response = exchange.response
            if (response == null || (didCompleteWithError != null && !exchange.oversized)) {
                exchange.finish(Result.failure(networkFailure(didCompleteWithError)))
                return
            }
            val body = exchange.body.toByteArray()
            exchange.finish(Result.success(Reply(response.statusCode.toInt(), response.headers(), Buffer().write(body), if (exchange.oversized) MAX_BODY_BYTES else body.size.toLong())))
        }
    }

    private val session = RoutedSession(::open)

    private fun open(): NSURLSession = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            SessionRoute.apply(this)
            HTTPShouldSetCookies = false
            HTTPCookieAcceptPolicy = NSHTTPCookieAcceptPolicy.NSHTTPCookieAcceptPolicyNever
            HTTPCookieStorage = null
            URLCache = null
            URLCredentialStorage = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            HTTPMaximumConnectionsPerHost = if (isDirect) 24 else 6
            if (isDirect) connectionProxyDictionary = emptyMap<Any?, Any?>()
        },
        delegate, null
    )

    private fun find(task: NSURLSessionTask): Exchange? = synchronized(exchanges) { exchanges[task] }

    fun start(request: NSURLRequest, onStarted: (NSURLSessionTask) -> Unit, finish: (Result<Reply>) -> Unit) {
        val task = session.current().dataTaskWithRequest(request)
        synchronized(exchanges) { exchanges[task] = Exchange(finish) }
        onStarted(task)
        task.resume()
    }

    companion object {
        val shared by lazy { Transport(isDirect = false) }
        val direct by lazy { Transport(isDirect = true) }
    }
}

private fun NSHTTPURLResponse.headers(): Map<String, String> = allHeaderFields.entries.associate { (name, value) -> name.toString() to value.toString() }

internal fun networkFailure(error: NSError?): IOException {
    val message = error?.localizedDescription ?: "no response"
    return when (error?.code) {
        NSURLErrorTimedOut -> java.net.SocketTimeoutException(message)
        NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorNotConnectedToInternet -> java.net.UnknownHostException(message)
        NSURLErrorCannotConnectToHost, NSURLErrorNetworkConnectionLost -> java.net.ConnectException(message)
        NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasBadDate,
        NSURLErrorServerCertificateHasUnknownRoot, NSURLErrorServerCertificateNotYetValid -> javax.net.ssl.SSLHandshakeException(message)
        else -> IOException(message)
    }
}
