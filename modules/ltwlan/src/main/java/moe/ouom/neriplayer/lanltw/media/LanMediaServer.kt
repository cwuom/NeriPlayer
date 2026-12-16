package moe.ouom.neriplayer.lanltw.media

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.PrintWriter
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.SynchronousQueue
import moe.ouom.neriplayer.common.logging.NPLogger

/** Session-only resource server. Paths come exclusively from the private resource registry. */
class LanMediaServer internal constructor(maxHttpWorkers: Int) : NanoHTTPD(0) {
    constructor() : this(MAX_HTTP_WORKERS)
    private data class Resource(
        val byteLength: Long?, val mime: String, val transfers: Semaphore, val storageBytes: Long,
        val progressive: Boolean, val open: (Long, Long?) -> LanMediaStreamInput, val cleanup: () -> Unit,
        val completeAudio: Boolean = false,
        val localFile: File? = null, val modifiedAt: Long = 0, val lazyArtwork: Boolean = false,
        var readers: Int = 0, var retired: Boolean = false
    )
    private data class Grant(val peer: String, val streams: MutableMap<LanMediaTransfer, Resource> = mutableMapOf())
    private data class Body(val input: InputStream, val length: Long?, val contentRange: String? = null)
    private val resources = mutableMapOf<String, Resource>()
    private val grants = mutableMapOf<String, Grant>()
    private val audioTransfers = Semaphore(2)
    private val completeAudioTransfers = Semaphore(MAX_PROGRESSIVE_TRANSFERS)
    private val presentationTransfers = Semaphore(2)
    private val artworkTransfers = Semaphore(2)
    private val progressiveTransfers = Semaphore(MAX_PROGRESSIVE_TRANSFERS)
    private var stopped = false
    private val retired = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Resource, Boolean>())
    private val runner = BoundedRunner(maxHttpWorkers)
    init { setAsyncRunner(runner) }

    fun grant(peer: String): String {
        val token = UUID.randomUUID().toString()
        val previous = synchronized(this) {
            check(!stopped) { "LOCAL_TRANSFER" }
            detachGrants(peer).also { grants[token] = Grant(peer) }
        }
        previous.forEach(::cancel)
        return token
    }

    fun revoke(peer: String) {
        synchronized(this) { detachGrants(peer) }.forEach(::cancel)
    }

    private fun detachGrants(peer: String): List<LanMediaTransfer> {
        val tokens = grants.filterValues { it.peer == peer }.keys.toList()
        return tokens.flatMap { grants.remove(it)?.streams?.keys.orEmpty() }
    }

    fun publish(id: String, file: File, mime: String) {
        require(file.isFile && file.length() > 0)
        registerSnapshot(id, LanReadableMedia.file(file), mime) { file.delete() }
    }

    fun publishCompleteAudio(id: String, file: File, mime: String) {
        require(file.isFile && file.length() in 1..MAX_COMPLETE_AUDIO_BYTES)
        registerSnapshot(id, LanReadableMedia.file(file), mime, completeAudio = true, localFile = file) { file.delete() }
    }

    @Synchronized fun borrowCompleteAudio(id: String): LanMediaFileLease? {
        if (stopped) return null
        val resource = resources[id]?.takeIf { it.completeAudio } ?: return null
        val file = resource.localFile ?: return null
        if (!file.isFile || file.length() != resource.byteLength || file.lastModified() != resource.modifiedAt) return null
        resource.readers++
        return LanMediaFileLease(file, checkNotNull(resource.byteLength)) {
            synchronized(this) { releaseReader(resource) }
        }
    }

    fun publishLazyArtwork(id: String, load: () -> ByteArray?) {
        register(id, Resource(null, "image/png", artworkTransfers, 0, progressive = false,
            open = { offset, _ ->
                check(offset == 0L) { "LOCAL_COVER" }
                val bytes = checkNotNull(load()) { "LOCAL_COVER" }
                check(bytes.size in 1..MAX_ARTWORK_BYTES) { "LOCAL_COVER" }
                LanMediaStreamInput(bytes.inputStream(), bytes.size.toLong())
            }, cleanup = {}, lazyArtwork = true))
    }

    fun publishBorrowed(id: String, source: LanReadableMedia, mime: String) = registerSnapshot(id, source, mime) {}

    /** opens an independent data source for each HTTP request, with a null length reading through EOF */
    fun publishStream(id: String, mime: String, byteLength: Long?, open: (offset: Long, length: Long?) -> LanMediaStreamInput) {
        require(byteLength == null || byteLength > 0)
        register(id, Resource(byteLength, mime, progressiveTransfers, 0, progressive = true, open = open, cleanup = {}))
    }

    private fun registerSnapshot(id: String, source: LanReadableMedia, mime: String,
        completeAudio: Boolean = false, localFile: File? = null, cleanup: () -> Unit) {
        require(source.byteLength > 0)
        val presentation = source.byteLength <= LanPresentationCodec.MAX_BYTES &&
            (mime == "application/json" || mime == "image/png")
        val transfers = if (completeAudio) completeAudioTransfers else if (presentation) presentationTransfers else audioTransfers
        register(id, Resource(source.byteLength, mime, transfers, source.byteLength, progressive = false,
            open = { offset, limit -> openSnapshot(source, offset, limit, completeAudio) }, cleanup = cleanup,
            completeAudio = completeAudio, localFile = localFile, modifiedAt = localFile?.lastModified() ?: 0))
    }

    private fun openSnapshot(source: LanReadableMedia, offset: Long, limit: Long?, ranges: Boolean): LanMediaStreamInput {
        val input = source.open()
        if (!ranges) return LanMediaStreamInput(input, source.byteLength)
        try {
            var left = offset
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped > 0) left -= skipped else {
                    check(input.read() >= 0) { "SOURCE_CHANGED" }
                    left--
                }
            }
            val available = source.byteLength - offset
            return LanMediaStreamInput(input, limit?.coerceAtMost(available) ?: available)
        } catch (failure: Throwable) { input.close(); throw failure }
    }

    @Synchronized private fun register(id: String, resource: Resource) {
        require(id.matches(resourceId) && resource.mime.isNotBlank() && resource.mime.all { it in ' '..'~' })
        check(!stopped) { "LOCAL_TRANSFER" }
        if (resource.storageBytes > 0) {
            val budget = if (resource.completeAudio) COMPLETE_AUDIO_BUDGET else SNAPSHOT_BUDGET
            val available = budget - resources.values.filter { it.completeAudio == resource.completeAudio }.sumOf { it.storageBytes } -
                retired.filter { it.completeAudio == resource.completeAudio }.sumOf { it.storageBytes }
            check(resource.storageBytes <= available) { "LOCAL_STORAGE" }
        }
        require(id !in resources)
        resources[id] = resource
    }

    fun retire(id: String) {
        val active = synchronized(this) {
            val resource = resources.remove(id) ?: return
            retireResource(resource)
            if (resource.progressive) {
                grants.values.flatMap { grant -> grant.streams.filterValues { it === resource }.keys }
            } else emptyList()
        }
        active.forEach(::cancel)
    }

    private fun retireResource(resource: Resource) {
        resource.retired = true
        if (resource.readers == 0) resource.cleanup() else retired.add(resource)
    }

    override fun serve(session: IHTTPSession): Response =
        serveResource(session).apply {
            closeConnection(true)
            addHeader("Cache-Control", "no-store")
        }

    override fun useGzipWhenAccepted(r: Response) = false

    private fun serveResource(session: IHTTPSession): Response {
        if (session.method != Method.GET && session.method != Method.HEAD) return failure(Response.Status.METHOD_NOT_ALLOWED)
        val id = session.uri.removePrefix("/media/")
        if (session.uri != "/media/$id" || !id.matches(resourceId)) return failure(Response.Status.NOT_FOUND)
        val authorization = session.headers["authorization"] ?: return unauthorized()
        if (!authorization.startsWith("Bearer ", ignoreCase = true)) return unauthorized()
        val token = authorization.substring("Bearer ".length)
        val (resource, transfer) = synchronized(this) {
            val grant = grants[token] ?: return unauthorized()
            val resource = resources[id] ?: return failure(Response.Status.NOT_FOUND)
            if (session.method == Method.HEAD) return head(resource)
            val transfer = acquire(grant, resource) ?: return busy().also {
                NPLogger.d(TAG, "stage=transfer-busy peer=${grant.peer.take(8)} mime=${resource.mime} peerStreams=${grant.streams.size}")
            }
            resource to transfer
        }
        val range = if ((resource.progressive || resource.completeAudio) && session.headers["if-range"] == null) {
            LanMediaByteRange.parse(session.headers["range"])
        } else null
        return serveTransfer(token, resource, transfer, range)
    }

    private fun acquire(grant: Grant, resource: Resource): LanMediaTransfer? {
        if (resource.progressive && grant.streams.values.count { it.progressive } >= MAX_STREAMS_PER_MEMBER) return null
        if (!resource.transfers.tryAcquire()) return null
        resource.readers++
        return LanMediaTransfer(resource.open) { transfer ->
            synchronized(this) {
                grant.streams.remove(transfer)
                resource.transfers.release()
                releaseReader(resource)
            }
        }.also { grant.streams[it] = resource }
    }

    private fun releaseReader(resource: Resource) {
        resource.readers--
        if (resource.retired && resource.readers == 0) {
            retired.remove(resource)
            resource.cleanup()
        }
    }

    private fun head(resource: Resource): Response {
        val empty = ByteArrayInputStream(byteArrayOf())
        val response = resource.byteLength?.let {
            newFixedLengthResponse(Response.Status.OK, resource.mime, empty, it)
        } ?: object : Response(Response.Status.OK, resource.mime, empty, 0) {
            // omit the unknown length while allowing NanoHTTPD to send the other HEAD headers
            override fun sendContentLengthHeaderIfNotAlreadyPresent(pw: PrintWriter, defaultSize: Long): Long = 0
        }
        return withRangeSupport(response, resource)
    }

    private fun serveTransfer(token: String, resource: Resource, transfer: LanMediaTransfer, range: LanMediaByteRange?): Response {
        try {
            val body = openBody(resource, transfer, range)
            if (body == null) {
                transfer.close()
                return failure(Response.Status.RANGE_NOT_SATISFIABLE).apply {
                    resource.byteLength?.let { addHeader("Content-Range", "bytes */$it") }
                }
            }
            val status = if (body.contentRange == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
            val stream = transfer.responseBody(body.input)
            val response = body.length?.let { newFixedLengthResponse(status, resource.mime, stream, it) }
                ?: newChunkedResponse(status, resource.mime, stream)
            body.contentRange?.let { response.addHeader("Content-Range", it) }
            return withRangeSupport(response, resource)
        } catch (error: Exception) {
            val cancelled = transfer.cancelled
            if (!cancelled) NPLogger.w(TAG, "stage=transfer-failed mime=${resource.mime} bytes=${resource.byteLength} " +
                "progressive=${resource.progressive} range=${range != null}", error)
            runCatching { transfer.close() }
            if (cancelled && synchronized(this) { token !in grants }) return unauthorized()
            return if ((resource.progressive || resource.lazyArtwork) && !cancelled) busy() else failure(Response.Status.NOT_FOUND)
        }
    }

    private fun openBody(resource: Resource, transfer: LanMediaTransfer, requested: LanMediaByteRange?): Body? {
        val total = resource.byteLength
        if (requested == null) return fullBody(transfer, total)
        if (total != null) {
            val range = requested.resolve(total) ?: return null
            val length = range.last - range.first + 1
            return rangeBody(openChecked(transfer, range.first, length), range, total)
        }
        val offset = requested.first ?: return fullBody(transfer, null)
        val probe = try {
            transfer.open(offset, null)
        } catch (error: Exception) {
            if (transfer.cancelled || offset == 0L) throw error
            return fullBody(transfer, null)
        }
        val remaining = probe.byteLength
        if (remaining != null && remaining in 0..(Long.MAX_VALUE - offset)) {
            val discoveredTotal = offset + remaining
            val range = requested.resolve(discoveredTotal) ?: return null
            return rangeBody(probe, range, discoveredTotal)
        }
        // a 206 response needs the final byte position before the body starts
        if (offset == 0L) return Body(probe.stream, null)
        transfer.discardInput()
        return fullBody(transfer, null)
    }

    private fun fullBody(transfer: LanMediaTransfer, length: Long?): Body {
        val input = openChecked(transfer, 0, length)
        return Body(input.stream, length ?: input.byteLength)
    }

    private fun openChecked(transfer: LanMediaTransfer, offset: Long, length: Long?): LanMediaStreamInput =
        transfer.open(offset, length).also { input ->
            check(input.byteLength == null || input.byteLength >= (length ?: 0)) { "Incomplete media source" }
        }

    private fun rangeBody(input: LanMediaStreamInput, range: LongRange, total: Long) =
        Body(input.stream, range.last - range.first + 1, "bytes ${range.first}-${range.last}/$total")

    private fun withRangeSupport(response: Response, resource: Resource): Response = response.apply {
        if (resource.progressive || resource.completeAudio) addHeader("Accept-Ranges", "bytes")
    }

    private fun unauthorized() = failure(Response.Status.UNAUTHORIZED).apply { addHeader("WWW-Authenticate", "Bearer") }
    private fun busy() = failure(Response.Status.SERVICE_UNAVAILABLE).apply { addHeader("Retry-After", "1") }
    private fun failure(status: Response.Status) = newFixedLengthResponse(status, MIME_PLAINTEXT, status.description)
    private fun cancel(transfer: LanMediaTransfer) { runCatching { transfer.cancel() } }

    override fun stop() {
        val transfers = synchronized(this) {
            if (stopped) return
            stopped = true
            val active = grants.values.flatMap { it.streams.keys }
            grants.clear()
            resources.values.forEach(::retireResource)
            resources.clear()
            active
        }
        try {
            super.stop()
        } finally {
            try {
                transfers.forEach(::cancel)
            } finally {
                runner.shutdown()
            }
        }
    }

    override fun createClientHandler(socket: Socket, inputStream: InputStream): ClientHandler = MediaClient(socket, inputStream)

    private inner class MediaClient(private val socket: Socket, input: InputStream) : ClientHandler(input, socket) {
        fun rejectBusy() {
            try {
                socket.getOutputStream().write(BUSY_RESPONSE)
                socket.shutdownOutput()
            } catch (_: java.io.IOException) {
                // 客户端可能已经取消请求
            } finally { close() }
        }
    }

    private class BoundedRunner(maxHttpWorkers: Int) : AsyncRunner {
        private val clients = ConcurrentHashMap.newKeySet<ClientHandler>()
        // leave workers available for metadata and short backpressure replies in a full room
        private val pool = ThreadPoolExecutor(0, maxHttpWorkers, 20, TimeUnit.SECONDS, SynchronousQueue<Runnable>(),
            { task -> Thread(task, "lan-media").apply { isDaemon = true } })
        override fun exec(clientHandler: ClientHandler) {
            clients.add(clientHandler)
            try { pool.execute(clientHandler) } catch (_: java.util.concurrent.RejectedExecutionException) {
                clients.remove(clientHandler)
                NPLogger.w(TAG, "stage=workers-exhausted clients=${clients.size}")
                (clientHandler as MediaClient).rejectBusy()
            }
        }
        override fun closed(clientHandler: ClientHandler) { clients.remove(clientHandler) }
        override fun closeAll() { clients.forEach { it.close() }; clients.clear() }
        fun shutdown() { closeAll(); pool.shutdownNow() }
    }

    private companion object {
        const val TAG = "LAN-MediaServer"
        val resourceId = Regex("[a-f0-9-]{36}")
        const val MAX_PROGRESSIVE_TRANSFERS = 16
        const val MAX_STREAMS_PER_MEMBER = 2
        const val MAX_ARTWORK_BYTES = 256 * 1024
        const val MAX_HTTP_WORKERS = 24
        val BUSY_RESPONSE = "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII)
        const val SNAPSHOT_BUDGET = 2 * moe.ouom.neriplayer.data.model.lan.LanLocalMedia.MAX_BYTES + 32L * 1024 * 1024
        const val MAX_COMPLETE_AUDIO_BYTES = 1024L * 1024 * 1024
        const val COMPLETE_AUDIO_BUDGET = 2 * MAX_COMPLETE_AUDIO_BYTES
    }
}
