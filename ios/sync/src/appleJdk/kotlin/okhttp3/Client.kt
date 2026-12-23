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

/** 归档里的文件最大 12 MB，多收一点让上层报“太大”，再多就直接断开 */
private const val MAX_BODY_BYTES = 13L * 1024 * 1024
private const val MAX_REDIRECTS = 20

private const val DEFAULT_IDLE_MS = 60_000L

/** [callMs] 限制整个请求，0 表示不限；[idleMs] 是多久没有任何数据往来才放弃，慢网络传大文件不会被它掐断 */
class OkHttpClient internal constructor(
    internal val callMs: Long,
    internal val idleMs: Long,
    internal val followsRedirects: Boolean,
    /** 只管长连接：隔多久问一次对面还在不在，0 表示不问 */
    private val pingMs: Long,
    /** 局域网里直接连，不走系统代理；正文不等收全，边收边读 */
    internal val isDirect: Boolean,
    internal val interceptors: List<Interceptor>
) {
    constructor() : this(0L, DEFAULT_IDLE_MS, true, 0L, false, emptyList())

    fun newCall(request: Request): Call = Call(this, request)
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket = openWebSocket(request, listener, pingMs, isDirect)
    fun newBuilder(): Builder = Builder(this, pingMs)

    class Builder internal constructor(client: OkHttpClient, private var pingMs: Long) {
        constructor() : this(OkHttpClient(), 0L)

        private var callMs = client.callMs
        private var idleMs = client.idleMs
        private var followsRedirects = client.followsRedirects
        private var isDirect = client.isDirect
        private val interceptors = client.interceptors.toMutableList()

        fun callTimeout(amount: Long, unit: TimeUnit): Builder = apply { callMs = unit.toMillis(amount) }
        fun connectTimeout(@Suppress("UNUSED_PARAMETER") amount: Long, @Suppress("UNUSED_PARAMETER") unit: TimeUnit): Builder = this
        fun readTimeout(amount: Long, unit: TimeUnit): Builder = apply { idleMs = unit.toMillis(amount).takeIf { it > 0 } ?: DEFAULT_IDLE_MS }
        fun writeTimeout(@Suppress("UNUSED_PARAMETER") amount: Long, @Suppress("UNUSED_PARAMETER") unit: TimeUnit): Builder = this
        fun pingInterval(amount: Long, unit: TimeUnit): Builder = apply { pingMs = unit.toMillis(amount) }
        fun followRedirects(follow: Boolean): Builder = apply { followsRedirects = follow }
        fun followSslRedirects(@Suppress("UNUSED_PARAMETER") follow: Boolean): Builder = this
        fun proxy(@Suppress("UNUSED_PARAMETER") proxy: java.net.Proxy): Builder = apply { isDirect = true }
        fun addInterceptor(interceptor: Interceptor): Builder = apply { interceptors += interceptor }
        fun build(): OkHttpClient = OkHttpClient(callMs, idleMs, followsRedirects, pingMs, isDirect, interceptors.toList())
    }
}

/** 只对 [Call.execute] 起作用 */
fun interface Interceptor {
    fun intercept(chain: Chain): Response

    interface Chain {
        fun request(): Request
        fun proceed(request: Request): Response
    }
}

class Call internal constructor(private val client: OkHttpClient, private val request: Request) {
    private val timeout = CallTimeout()
    private var task: NSURLSessionTask? = null
    private var redirects = 0

    @Volatile private var cancelled = false
    @Volatile private var finished = false
    @Volatile private var expired = false

    fun timeout(): CallTimeout = timeout
    fun isCanceled(): Boolean = cancelled

    fun cancel() {
        cancelled = true
        synchronized(this) { task }?.cancel()
    }

    fun execute(): Response = execute(request, client.interceptors)

    private fun execute(request: Request, remaining: List<Interceptor>): Response {
        val next = remaining.firstOrNull() ?: return transfer(request)
        return next.intercept(object : Interceptor.Chain {
            override fun request(): Request = request
            override fun proceed(request: Request): Response = execute(request, remaining.drop(1))
        })
    }

    private fun transfer(request: Request): Response {
        val condition = NSCondition()
        var outcome: Result<Response>? = null
        start(request) { result ->
            condition.lock()
            outcome = result
            condition.signal()
            condition.unlock()
        }
        condition.lock()
        while (outcome == null) condition.wait()
        condition.unlock()
        return outcome!!.getOrThrow()
    }

    /** 直连时正文还在路上，结果是在收数据的那条队列上通知的，在里面读正文会等死自己，所以换个地方通知 */
    fun enqueue(callback: Callback) = start(request) { result ->
        val report = { result.fold({ callback.onResponse(this, it) }, { callback.onFailure(this, it as IOException) }) }
        if (client.isDirect) dispatch_async(dispatch_get_global_queue(0, 0u), report) else report()
    }

    private fun start(request: Request, finish: (Result<Response>) -> Unit) {
        val budget = timeout.milliseconds.takeIf { it > 0 } ?: client.callMs
        if (budget > 0) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, budget * NSEC_PER_MSEC.toLong()), dispatch_get_global_queue(0, 0u)) {
                if (!finished) {
                    expired = true
                    synchronized(this) { task }?.cancel()
                }
            }
        }
        send(request) { result ->
            finished = true
            finish(if (expired && result.isFailure) Result.failure(java.net.SocketTimeoutException("timeout")) else result)
        }
    }

    private fun send(request: Request, finish: (Result<Response>) -> Unit) {
        val native = request.toNative(client.idleMs) ?: return finish(Result.failure(IOException("invalid url")))
        (if (client.isDirect) Transport.direct else Transport.shared).start(native, onStarted = { started ->
            synchronized(this) { task = started }
            if (cancelled || expired) started.cancel()
        }) { result ->
            val reply = result.getOrElse { return@start finish(Result.failure(it)) }
            val response = Response(request, reply.code, reply.headers, ResponseBody(reply.body, reply.length, reply.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value))
            val next = if (client.followsRedirects && redirects < MAX_REDIRECTS) redirect(request, response) else null
            if (next == null) return@start finish(Result.success(response))
            redirects++
            response.close()
            send(next, finish)
        }
    }

    /** 换了服务器就不带登录信息；会改写数据的请求只跟随 307 和 308，和 OkHttp 一致 */
    private fun redirect(request: Request, response: Response): Request? {
        if (response.code !in setOf(300, 301, 302, 303, 307, 308)) return null
        val target = response.header("Location")?.let(request.url::resolve) ?: return null
        val keepsMethod = response.code == 307 || response.code == 308 || request.method in setOf("GET", "HEAD", "PROPFIND")
        val sameServer = target.scheme == request.url.scheme && target.host == request.url.host && target.port == request.url.port
        return Request(
            target,
            if (keepsMethod) request.method else "GET",
            request.headers.filter { sameServer || !it.first.equals("Authorization", ignoreCase = true) },
            request.body.takeIf { keepsMethod }
        )
    }
}

private fun Request.toNative(idleMs: Long): NSURLRequest? {
    val address = NSURL.URLWithString(url.newBuilder().fragment(null).build().toString()) ?: return null
    return NSMutableURLRequest.requestWithURL(address).apply {
        setHTTPMethod(method)
        setTimeoutInterval(idleMs / 1000.0)
        headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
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

    private val exchanges = HashMap<ULong, Exchange>()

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
            val exchange = synchronized(exchanges) { exchanges.remove(task.taskIdentifier.toULong()) } ?: return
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

    private val session = NSURLSession.sessionWithConfiguration(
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

    private fun find(task: NSURLSessionTask): Exchange? = synchronized(exchanges) { exchanges[task.taskIdentifier.toULong()] }

    fun start(request: NSURLRequest, onStarted: (NSURLSessionTask) -> Unit, finish: (Result<Reply>) -> Unit) {
        val task = session.dataTaskWithRequest(request)
        synchronized(exchanges) { exchanges[task.taskIdentifier.toULong()] = Exchange(finish) }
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
        else -> IOException(message)
    }
}
