package moe.ouom.neriplayer.core.player.lan.artwork

import java.io.Closeable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Request

internal class LanQueueArtworkClient(http: OkHttpClient) : Closeable {
    private class Endpoint(val control: HttpUrl, val port: Int, val token: String)
    private val http = http.newBuilder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(13, TimeUnit.SECONDS).build()
    private val lock = Any()
    private val permits = Semaphore(2)
    private val calls = mutableMapOf<Call, String>()
    private val sessionId = UUID.randomUUID().toString()
    private var endpoint: Endpoint? = null
    private var urls = emptySet<String>()
    private var generation = 0L
    private var closed = false

    fun setEndpoint(control: HttpUrl, port: Int, token: String) {
        require(port in 1..65535 && token.isNotBlank())
        val cancelled = synchronized(lock) {
            if (closed) return
            val current = endpoint
            if (current?.control == control && current.port == port && current.token == token) return
            generation++
            endpoint = Endpoint(control, port, token)
            calls.keys.toList()
        }
        cancelled.forEach(Call::cancel)
    }

    fun update(queue: LanQueueState) {
        val next = queueArtworkReferences(queue).values.toSet()
        val cancelled = synchronized(lock) {
            if (closed) return
            urls = next
            calls.filterValues { it !in next }.keys.toList()
        }
        cancelled.forEach(Call::cancel)
    }

    fun request(url: String): LanQueueArtworkRequest? = synchronized(lock) {
        val target = endpoint ?: return@synchronized null
        if (closed || url !in urls) return@synchronized null
        val ticket = generation
        LanQueueArtworkRequest(scopedKey(url, ticket)) { fetch(url, target, ticket) }
    }

    fun cacheKey(url: String): String? = synchronized(lock) {
        if (closed || endpoint == null || url !in urls) null else scopedKey(url, generation)
    }

    private fun scopedKey(url: String, ticket: Long): String =
        "lan-queue-artwork:$sessionId:$ticket:${queueArtworkId(url)}"

    private fun current(url: String, target: Endpoint, ticket: Long): Boolean = synchronized(lock) {
        !closed && generation == ticket && endpoint === target && url in urls
    }

    private fun requireCurrent(url: String, target: Endpoint, ticket: Long) {
        if (!current(url, target, ticket)) throw CancellationException("LAN artwork changed")
    }

    private suspend fun fetch(url: String, target: Endpoint, ticket: Long): ByteArray? = permits.withPermit {
        withTimeout(15_000) {
            repeat(7) { attempt ->
                currentCoroutineContext().ensureActive()
                requireCurrent(url, target, ticket)
                val result = try { fetchOnce(url, target, ticket) }
                catch (failure: IOException) {
                    requireCurrent(url, target, ticket)
                    throw failure
                }
                requireCurrent(url, target, ticket)
                if (result != null) return@withTimeout result
                if (attempt < 6) delay(minOf(250L shl attempt, 4_000))
            }
            null
        }
    }

    private suspend fun fetchOnce(url: String, target: Endpoint, ticket: Long): ByteArray? = withContext(Dispatchers.IO) {
        coroutineScope {
            val local = target.control.newBuilder().scheme("http").port(target.port).username("").password("")
                .encodedPath("/media/${queueArtworkId(url)}").query(null).fragment(null).build()
            val call = http.newCall(Request.Builder().url(local).header("Authorization", "Bearer ${target.token}")
                .header("Accept-Encoding", "identity").build())
            synchronized(lock) {
                requireCurrent(url, target, ticket)
                calls[call] = url
            }
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (response.code == 503 || response.code == 404) return@coroutineScope null
                    if (response.code != 200 || response.body.contentLength() > MAX_QUEUE_ARTWORK_BYTES ||
                        !response.header("Content-Type").orEmpty().substringBefore(';').equals("image/png", true)) {
                        throw IOException("LAN_ARTWORK")
                    }
                    val output = ByteArrayOutputStream()
                    response.body.byteStream().use { input ->
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0 || output.size() + count > MAX_QUEUE_ARTWORK_BYTES) throw IOException("LAN_ARTWORK")
                            output.write(buffer, 0, count)
                        }
                    }
                    if (output.size() == 0) throw IOException("LAN_ARTWORK")
                    output.toByteArray()
                }
            } finally {
                synchronized(lock) { calls.remove(call) }
                cancellation.cancelAndJoin()
            }
        }
    }

    override fun close() {
        val cancelled = synchronized(lock) {
            if (closed) return
            closed = true
            generation++
            endpoint = null
            urls = emptySet()
            calls.keys.toList().also { calls.clear() }
        }
        cancelled.forEach(Call::cancel)
    }
}
