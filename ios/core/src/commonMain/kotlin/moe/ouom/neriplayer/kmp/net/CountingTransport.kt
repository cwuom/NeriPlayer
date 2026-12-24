package moe.ouom.neriplayer.kmp.net

import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** 顺带数一数收到多少字节，给流量统计用 */
@OptIn(ExperimentalAtomicApi::class)
internal class CountingTransport(private val transport: HttpTransport) : HttpTransport {
    private val received = AtomicLong(0L)

    override suspend fun execute(request: HttpRequest): HttpResponse =
        transport.execute(request).also { received.addAndFetch(it.body.size.toLong()) }

    fun take(): Long = received.exchange(0L)
}
