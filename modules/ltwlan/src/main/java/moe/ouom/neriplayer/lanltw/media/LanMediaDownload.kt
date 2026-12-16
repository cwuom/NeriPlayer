package moe.ouom.neriplayer.lanltw.media

import java.io.Closeable
import java.io.File
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lan.LanLocalMedia
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Response

/** Endpoint host is supplied by the connected control session, never by track metadata. */
class LanMediaDownload(http: OkHttpClient) {
    private val client = http.newBuilder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS).build()

    suspend fun fetch(controlEndpoint: HttpUrl, port: Int, token: String, media: LanLocalMedia,
        directory: File, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        require(media.valid()) { "SOURCE" }
        return fetchResource(controlEndpoint, port, token, LanFileResource(media.mediaId, media.sha256, media.byteLength, media.mimeType),
            directory, LanLocalMedia.MAX_BYTES, progress)
    }
    suspend fun fetchResource(controlEndpoint: HttpUrl, port: Int, token: String, media: LanFileResource,
        directory: File, maxBytes: Long, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        require(media.valid(maxBytes) && port in 1..65535 && token.isNotBlank()) { "SOURCE" }
        val url = controlEndpoint.newBuilder().scheme("http").port(port).username("").password("")
            .encodedPath("/media/${media.mediaId}").query(null).fragment(null).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("Accept-Encoding", "identity").build()
        return withTimeoutOrNull(300_000) {
            var connectionFailures = 0
            while (true) {
                val result = try {
                    attempt(request, media, directory, maxBytes, progress) { ++connectionFailures <= 2 }
                } catch (error: IOException) {
                    ensureActive()
                    NPLogger.fallback(TAG, "stage=fetch-retry failures=${connectionFailures + 1} mime=${media.mimeType} bytes=${media.byteLength}", error)
                    if (++connectionFailures > 2) throw IllegalStateException("LOCAL_TRANSFER", error)
                    null
                }
                if (result != null) return@withTimeoutOrNull result
                delay(1000)
            }
            @Suppress("UNREACHABLE_CODE") error("SOURCE")
        } ?: error("LOCAL_TRANSFER")
    }
    private suspend fun attempt(request: Request, media: LanFileResource, directory: File, maxBytes: Long,
        progress: (Long, Long) -> Unit, retryConnection: () -> Boolean): File? {
        var completed: File? = null
        try { return withContext(Dispatchers.IO) {
        coroutineScope {
            val call = client.newCall(request)
            val active = AtomicReference(call)
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { active.get().cancel() }
            }
            var receivedHeaders = false
            try {
                call.execute().use { response ->
                    receivedHeaders = true
                    if (response.code == 503) return@coroutineScope null
                    verifyResponse(response, media, 0)
                    var received = 0L
                    val snapshot = LanFileSnapshot.create(directory, maxBytes,
                        open = { ResumableInput(client, request, media, response, active, retryConnection) }
                    ) { input, bytes ->
                        val count = input.read(bytes)
                        if (count > 0) {
                            received += count
                            check(received <= media.byteLength) { "AUDIO_CONTENT" }
                            progress(received, media.byteLength)
                        }
                        count
                    }
                    if (snapshot.byteLength != media.byteLength || snapshot.sha256 != media.sha256) {
                        NPLogger.w(TAG, "stage=content-mismatch received=${snapshot.byteLength} expected=${media.byteLength} mime=${media.mimeType}")
                        snapshot.file.delete(); error("AUDIO_CONTENT")
                    }
                    snapshot.file.also { completed = it }
                }
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (!receivedHeaders || error is SocketException || error is SocketTimeoutException) throw error
                throw IllegalStateException("LOCAL_TRANSFER", error)
            } finally { cancellation.cancelAndJoin() }
        }
        } } catch (error: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { completed?.delete() }
            throw error
        }
    }
}

private const val TAG = "LAN-MediaDownload"

private fun verifyResponse(response: Response, media: LanFileResource, offset: Long, ranged: Boolean = false) {
    // 抛出的错误码会合并多种原因，具体差异只在这里看得到
    if (response.code != (if (ranged) 206 else 200) || response.body.contentLength() != media.byteLength - offset) NPLogger.w(TAG,
        "stage=response-mismatch status=${response.code} length=${response.body.contentLength()} offset=$offset expected=${media.byteLength} ranged=$ranged")
    check(response.code == if (ranged) 206 else 200) { "LOCAL_TRANSFER" }
    check(response.body.contentLength() == media.byteLength - offset) { "AUDIO_CONTENT" }
    if (ranged) check(response.header("Content-Range") ==
        "bytes $offset-${media.byteLength - 1}/${media.byteLength}") { "AUDIO_CONTENT" }
}

/** 所有重试仍校验同一文件摘要，已经写入的前缀不重复下载或重置进度 */
private class ResumableInput(
    private val client: OkHttpClient,
    private val request: Request,
    private val media: LanFileResource,
    private var response: Response,
    private val active: AtomicReference<Call>,
    private val retryConnection: () -> Boolean,
) : Closeable {
    private var input = response.body.byteStream()
    private var position = 0L

    suspend fun read(bytes: ByteArray): Int {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val count = input.read(bytes)
                if (count < 0 && position < media.byteLength) throw EOFException("LOCAL_TRANSFER")
                if (count > 0) position += count
                return count
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                resume(failure)
            }
        }
    }

    private suspend fun resume(original: IOException) {
        var failure = original
        while (true) {
            currentCoroutineContext().ensureActive()
            NPLogger.fallback(TAG, "stage=resume position=$position total=${media.byteLength} mime=${media.mimeType}", failure)
            if (!retryConnection()) throw IllegalStateException("LOCAL_TRANSFER", failure)
            response.close()
            var next: Response? = null
            try {
                next = rangeResponse()
                verifyResponse(next, media, position, ranged = true)
                response = next
                input = next.body.byteStream()
                return
            } catch (error: IOException) {
                next?.close()
                currentCoroutineContext().ensureActive()
                failure = error
            } catch (error: Throwable) {
                next?.close()
                throw error
            }
        }
    }

    private suspend fun rangeResponse(): Response {
        val ranged = request.newBuilder().header("Range", "bytes=$position-").build()
        while (true) {
            val call = client.newCall(ranged)
            active.set(call)
            currentCoroutineContext().ensureActive()
            val next = call.execute()
            if (next.code != 503) return next
            next.close()
            delay(1000)
        }
    }

    override fun close() = response.close()
}
