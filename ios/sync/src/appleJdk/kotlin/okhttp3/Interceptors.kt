package okhttp3

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.jdk.synchronized

fun interface Interceptor {
    fun intercept(chain: Chain): Response

    interface Chain {
        fun request(): Request
        fun proceed(request: Request): Response

        /** 应用拦截器在连接之前执行，此时为空 */
        fun connection(): Connection?
    }
}

/** 依次执行 [interceptors]，都放行以后交给 [last] */
internal class InterceptorChain(
    private val interceptors: List<Interceptor>,
    private val request: Request,
    private val connection: Connection?,
    private val last: (Request) -> Response
) : Interceptor.Chain {
    override fun request(): Request = request
    override fun connection(): Connection? = connection

    override fun proceed(request: Request): Response {
        val next = interceptors.firstOrNull() ?: return last(request)
        return next.intercept(InterceptorChain(interceptors.drop(1), request, connection, last))
    }
}

/** 已经连上的服务器。[handshake] 不为空说明证书已经核对过 */
interface Connection {
    fun route(): Route
    fun handshake(): Handshake?
}

class Route internal constructor(val proxy: Proxy, val socketAddress: InetSocketAddress)

class Handshake

enum class Protocol { HTTP_1_1, HTTP_2 }

fun interface Dns {
    fun lookup(hostname: String): List<InetAddress>

    companion object {
        val SYSTEM: Dns = Dns { InetAddress.getAllByName(it).toList() }
    }
}

class Cookie private constructor(val name: String, val value: String) {
    class Builder {
        private var name = ""
        private var value = ""
        fun name(name: String): Builder = apply { this.name = name }
        fun value(value: String): Builder = apply { this.value = value }
        fun domain(@Suppress("UNUSED_PARAMETER") domain: String): Builder = this
        fun build(): Cookie = Cookie(name, value)
    }
}

interface CookieJar {
    fun loadForRequest(url: HttpUrl): List<Cookie>
    fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>)

    companion object {
        val NO_COOKIES: CookieJar = object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> = emptyList()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
    }
}

/** 每个请求从连接到读完正文占一条线程，超出的排队 */
class Dispatcher {
    var maxRequests: Int = 64
    var maxRequestsPerHost: Int = 5

    private class Job(val host: String, val run: () -> Unit)

    private val waiting = ArrayDeque<Job>()
    private val running = ArrayList<Job>()

    internal fun enqueue(host: String, run: () -> Unit) {
        synchronized(this) { waiting.addLast(Job(host, run)) }
        promote()
    }

    private fun promote() {
        val ready = synchronized(this) {
            buildList {
                val iterator = waiting.iterator()
                while (iterator.hasNext() && running.size < maxRequests) {
                    val job = iterator.next()
                    if (running.count { it.host == job.host } >= maxRequestsPerHost) continue
                    iterator.remove()
                    running += job
                    add(job)
                }
            }
        }
        ready.forEach { job ->
            workers.launch {
                try {
                    job.run()
                } finally {
                    synchronized(this@Dispatcher) { running.remove(job) }
                    promote()
                }
            }
        }
    }

    private companion object {
        /** 不占用别处共用的那些线程，几个没有回音的服务器不会拖住读文件 */
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(256))
    }
}
