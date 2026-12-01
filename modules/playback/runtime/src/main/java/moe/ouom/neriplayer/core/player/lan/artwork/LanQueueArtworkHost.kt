package moe.ouom.neriplayer.core.player.lan.artwork

import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.lanltw.media.LanMediaServer

internal class LanQueueArtworkHost(
    private val server: LanMediaServer,
    private val load: suspend (String, Int) -> ByteArray?
) : Closeable {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(2)
    private var references = emptyMap<String, String>()
    private val ready = LinkedHashMap<String, ByteArray>(64, .75f, true)
    private val loading = mutableMapOf<String, Deferred<ByteArray?>>()
    private var retainedBytes = 0
    private var closed = false

    fun update(queue: LanQueueState) = synchronized(lock) {
        if (closed) return@synchronized
        val next = queueArtworkReferences(queue)
        for (id in references.keys - next.keys) {
            server.retire(id)
            ready.remove(id)?.let { retainedBytes -= it.size }
            loading.remove(id)?.cancel()
        }
        val added = next.keys - references.keys
        references = next
        for (id in added) {
            try { server.publishLazyArtwork(id) { fetch(id) } }
            catch (_: Exception) { references = references - id }
        }
    }

    private fun fetch(id: String): ByteArray? = runBlocking {
        val task = synchronized(lock) {
            if (closed) return@runBlocking null
            val url = references[id] ?: return@runBlocking null
            ready[id]?.let { return@runBlocking it }
            loading[id] ?: scope.async(start = CoroutineStart.LAZY) {
                permits.withPermit {
                    val bytes = withTimeoutOrNull(10_000) { load(url, 128) }
                        ?.takeIf { it.isNotEmpty() && it.size <= MAX_QUEUE_ARTWORK_BYTES }
                        ?: return@withPermit null
                    synchronized(lock) retain@{
                        if (closed || references[id] != url) return@retain null
                        retain(id, bytes)
                        bytes
                    }
                }
            }.also { loading[id] = it }
        }
        try { task.start(); task.await() }
        catch (_: CancellationException) { null }
        catch (_: Exception) { null }
        finally {
            synchronized(lock) {
                if (task.isCompleted && loading[id] === task) loading.remove(id)
            }
        }
    }

    private fun retain(id: String, bytes: ByteArray) {
        ready.put(id, bytes)?.let { retainedBytes -= it.size }
        retainedBytes += bytes.size
        while (ready.size > 64 || retainedBytes > 8 * 1024 * 1024) {
            val oldest = ready.entries.iterator()
            retainedBytes -= oldest.next().value.size
            oldest.remove()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            references.keys.forEach(server::retire)
            references = emptyMap()
            ready.clear()
            retainedBytes = 0
            loading.clear()
        }
        scope.cancel()
    }
}
