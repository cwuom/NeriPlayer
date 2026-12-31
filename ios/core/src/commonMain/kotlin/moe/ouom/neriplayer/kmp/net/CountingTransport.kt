package moe.ouom.neriplayer.kmp.net

import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** 顺带数一数收发多少字节，给流量统计用 */
@OptIn(ExperimentalAtomicApi::class)
internal class CountingTransport(private val transport: HttpTransport) : HttpTransport {
    private val total = AtomicLong(0L)

    override suspend fun execute(request: HttpRequest): HttpResponse =
        transport.execute(request).also { total.addAndFetch(it.body.size.toLong() + (request.body?.size ?: 0)) }

    fun take(): Long = total.exchange(0L)
}
