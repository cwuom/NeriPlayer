package moe.ouom.neriplayer.engine.network

import java.util.concurrent.atomic.AtomicLong
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient

/** 流量用在哪里，对应流量统计里的几行 */
enum class TrafficSource { CONTENT, SYNC, MODS, ROOMS }

/** 各处请求收发了多少字节。只数正文，局域网里的不算 */
object TrafficCount {
    private val totals = TrafficSource.entries.associateWith { AtomicLong() }

    /** 用它建的客户端，再照着改出来的那些也都算在 [source] 里 */
    fun client(source: TrafficSource): OkHttpClient.Builder = OkHttpClient.Builder().eventListener(Counter(totals.getValue(source)))

    /** 上次问过以后又用了多少 */
    fun take(source: TrafficSource): Long = totals.getValue(source).getAndSet(0L)

    private class Counter(private val total: AtomicLong) : EventListener() {
        override fun requestBodyEnd(call: Call, byteCount: Long) { total.addAndGet(byteCount) }
        override fun responseBodyEnd(call: Call, byteCount: Long) { total.addAndGet(byteCount) }
    }
}
