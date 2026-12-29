package moe.ouom.neriplayer.kmp.net

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import moe.ouom.neriplayer.engine.network.RoutedSession
import moe.ouom.neriplayer.engine.network.SessionRoute
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPCookieAcceptPolicy
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.posix.memcpy

internal actual fun createPlatformHttpTransport(): HttpTransport = UrlSessionTransport()

/** 直接用系统网络栈：HTTP/2、HTTP/3、压缩和代理都由系统处理，也不用往安装包里再塞一套网络库 */
@OptIn(ExperimentalForeignApi::class)
internal class UrlSessionTransport : HttpTransport {
    private val session = RoutedSession(::open)

    private fun open(): NSURLSession = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            SessionRoute.apply(this)
            // Cookie 由各平台客户端自己管，系统插手会把不同账号的登录态混在一起
            HTTPShouldSetCookies = false
            HTTPCookieAcceptPolicy = NSHTTPCookieAcceptPolicy.NSHTTPCookieAcceptPolicyNever
            HTTPCookieStorage = null
            URLCache = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            HTTPMaximumConnectionsPerHost = 6
            // 每次请求的时限只管多久没有动静，一直挤牙膏似的来数据也要有个头
            timeoutIntervalForResource = 120.0
        }
    )

    override suspend fun execute(request: HttpRequest): HttpResponse {
        val url = NSURL.URLWithString(request.url)
            ?: throw NeriException(ErrorKind.BAD_RESPONSE, "invalid url")
        val native = NSMutableURLRequest.requestWithURL(url).apply {
            setHTTPMethod(request.method)
            setTimeoutInterval(request.timeoutSeconds.toDouble())
            request.headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
            request.body?.let { setHTTPBody(it.toNSData()) }
        }
        return suspendCancellableCoroutine { continuation ->
            val task = session.current().dataTaskWithRequest(native) { data, response, error ->
                if (!continuation.isActive) return@dataTaskWithRequest
                val http = response as? NSHTTPURLResponse
                when {
                    error != null -> continuation.resumeWithException(error.toNeriException())
                    http == null -> continuation.resumeWithException(
                        NeriException(ErrorKind.BAD_RESPONSE, "response is not HTTP")
                    )
                    else -> continuation.resume(http.toResponse(url, data))
                }
            }
            continuation.invokeOnCancellation { task.cancel() }
            task.resume()
        }
    }

    private fun NSHTTPURLResponse.toResponse(url: NSURL, data: NSData?): HttpResponse {
        val fields = allHeaderFields
        val headers = fields.entries.associate { (key, value) -> key.toString().lowercase() to value.toString() }
        val cookies = NSHTTPCookie.cookiesWithResponseHeaderFields(fields, forURL = URL ?: url)
            .filterIsInstance<NSHTTPCookie>()
            .filter { it.value.isNotBlank() }
            .associate { it.name to it.value }
        return HttpResponse(statusCode.toInt(), headers, cookies, data?.toByteArray() ?: ByteArray(0), (URL ?: url).absoluteString.orEmpty())
    }

    private fun NSError.toNeriException(): NeriException {
        val kind = when (code) {
            NSURLErrorNotConnectedToInternet, NSURLErrorCannotConnectToHost, NSURLErrorCannotFindHost,
            NSURLErrorDNSLookupFailed, NSURLErrorNetworkConnectionLost -> ErrorKind.OFFLINE
            NSURLErrorTimedOut -> ErrorKind.TIMEOUT
            else -> ErrorKind.UNKNOWN
        }
        return NeriException(kind, "$domain $code: $localizedDescription")
    }
}

@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
