package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceGuard
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.network.http.RedirectTargetReuseInterceptor.FreshRedirectRoute
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
import moe.ouom.neriplayer.network.range.ResumableHttpRangeSupport
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.buffer
import okio.sink

/**
 * googlevideo 签名直链的并发分块下载
 *
 * 单条连接常常跑不满带宽，代理链路上尤其明显（Metrolist 下载用四路并发，NewPipe 用三线程分块）；
 * 签名直链里的 lmt 和 clen 又保证各分块来自同一份文件。分块并发拉进内存，再按顺序追加到工作文件，
 * 每块刷盘一次，恢复点仍是连续的已刷盘前缀。同一直链各条连接的速度能差十几倍，整首歌要等最慢那条，
 * 所以拖后腿的分块会用空闲名额再拉一次
 */
internal class AudioDownloadParallelRangeTransfer(
    private val hooks: AudioDownloadFileTransfer.Hooks,
    private val readBufferBytes: Long,
    private val sliceBytes: Long,
    private val workers: Int,
    private val hedging: SliceHedging?
) {
    internal class Spec(
        val client: OkHttpClient,
        val request: Request,
        val destFile: File,
        val displayFileName: String,
        val songId: Long,
        val songKey: String,
        val batchSessionId: Long?,
        val attemptId: Long?,
        val operationId: String?,
        val transferGeneration: Long?,
        val startNs: Long,
        val resumedBytes: Long,
        val totalBytes: Long,
        val expectedLastModified: String?
    )

    /** 分片响应和签名直链对不上，已写入的前缀也不可信 */
    private class SliceIntegrityException(message: String) : IOException(message)

    suspend fun download(job: Spec): DownloadedPayloadSummary {
        if (job.resumedBytes > job.totalBytes) {
            deleteWorkingFile(job, "parallel_resume_overflow")
            throw DownloadRangeRestartRequiredException()
        }
        val session = Session(job)
        val slices = planRangeSlices(job.resumedBytes, job.totalBytes, sliceBytes)
        NPLogger.d(
            LOG_TAG,
            "并发分块下载开始: file=${job.destFile.name}, resumed=${job.resumedBytes}/${job.totalBytes}, " +
                "slices=${slices.size}, workers=$workers"
        )
        try {
            writeSlices(session, slices)
        } catch (error: IOException) {
            NPLogger.d(LOG_TAG, session.describe("并发分块下载中断: ${error.javaClass.simpleName}"))
            throw translateFailure(job, error)
        }
        NPLogger.d(LOG_TAG, session.describe("并发分块下载完成"))
        return DownloadedPayloadSummary(
            actualBytes = job.totalBytes,
            expectedBytes = job.totalBytes,
            resumeMetadataAvailable = session.metadataWritten.get() != false
        )
    }

    private fun translateFailure(job: Spec, error: IOException): IOException = when {
        error is SliceIntegrityException -> {
            deleteWorkingFile(job, "parallel_invalid_slice")
            DownloadRangeRestartRequiredException(error)
        }
        error is ChunkRequestIOException && error.responseCode == HTTP_RANGE_NOT_SATISFIABLE -> {
            deleteWorkingFile(job, "parallel_range_not_satisfiable")
            DownloadRangeRestartRequiredException(error)
        }
        else -> error
    }

    private suspend fun writeSlices(session: Session, slices: List<ByteRangeSlice>) {
        val job = session.job
        val output = hooks.withWorkingFileMutation(
            job.songKey, "parallel_open_working_file", job.batchSessionId, job.attemptId, job.operationId
        ) {
            AudioDownloadTransferPolicy.openWorkingFileOutput(job.destFile, job.resumedBytes > 0L)
        }
        DownloadStorageSpaceGuard.global.guardOutput(
            output = output,
            root = job.destFile.parentFile ?: job.destFile,
            ownerKey = hooks.storageSpaceOwnerKey(job.operationId, job.attemptId, job.songKey, job.destFile),
            expectedAdditionalBytes = null
        ).use { guarded ->
            guarded.sink().buffer().use { sink ->
                fetchSlicesInOrder(
                    slices = slices,
                    workers = workers,
                    fetch = { attempt -> fetchSlice(session, attempt) },
                    consume = { slice, body ->
                        ensureNotCancelled(job)
                        sink.writeAll(body)
                        sink.flush()
                        syncDurable(output)
                        session.markDurable(slice.endExclusive)
                    },
                    windowSlices = workers * YOUTUBE_DOWNLOAD_PARALLEL_WINDOW_PER_WORKER,
                    hedging = hedging,
                    onProgress = session::onBytesReceived
                )
            }
        }
    }

    private suspend fun fetchSlice(session: Session, attempt: SliceAttempt): Buffer {
        val slice = attempt.slice
        val attemptJob = currentCoroutineContext().job
        if (attempt.hedge) {
            NPLogger.d(
                LOG_TAG,
                "并发分块对冲: file=${session.job.destFile.name}, start=${slice.start}, length=${slice.length}"
            )
        }
        val calls = SliceCalls()
        return cancelCallsWhenAbandoned(attemptJob, calls) {
            val body = Buffer()
            while (body.size < slice.length) {
                val rest = ByteRangeSlice(slice.start + body.size, slice.length - body.size)
                fetchWithShrinkingRange(session, attempt, rest, body, calls, attemptJob)
            }
            body
        }
    }

    /** 416 时和顺序分块一样逐级减半再试，最小 128KiB；旧路径能下的这里也能下 */
    private fun fetchWithShrinkingRange(
        session: Session,
        attempt: SliceAttempt,
        rest: ByteRangeSlice,
        body: Buffer,
        calls: SliceCalls,
        attemptJob: Job
    ) {
        val lengths = ResumableHttpRangeSupport.candidateChunkLengths(rest.length, rest.length)
            .map { minOf(it, rest.length) }
            .distinct()
        for ((index, length) in lengths.withIndex()) {
            try {
                fetchPiece(session, attempt, ByteRangeSlice(rest.start, length), body, calls, attemptJob)
                return
            } catch (error: ChunkRequestIOException) {
                if (error.responseCode != HTTP_RANGE_NOT_SATISFIABLE || index == lengths.lastIndex) throw error
            }
        }
    }

    private fun fetchPiece(
        session: Session,
        attempt: SliceAttempt,
        piece: ByteRangeSlice,
        body: Buffer,
        calls: SliceCalls,
        attemptJob: Job
    ) {
        val job = session.job
        val pieceRequest = AudioDownloadTransferPolicy.buildChunkResumeRequest(
            request = job.request,
            start = piece.start,
            length = piece.length,
            fingerprint = null
        ).newBuilder()
            .tag(SliceCalls::class.java, calls)
            .apply {
                // 实测同一节点上的对冲连接一样慢，让调度节点重新分配才有机会换到快的节点
                if (attempt.hedge) tag(FreshRedirectRoute::class.java, FreshRedirectRoute)
            }
            .build()
        val traffic = hooks.newTrafficAccumulator()
        val startedNs = System.nanoTime()
        try {
            hooks.executeTrackedCall(session.client, pieceRequest, job.songKey, job.operationId) { response ->
                val firstByteMs = elapsedMs(startedNs)
                val served = validateSliceResponse(session, piece, response)
                readPieceBody(job, attempt, served, response, body, attemptJob) { read -> traffic.add(read) }
                session.timings += SliceTiming(
                    start = piece.start,
                    firstByteMs = firstByteMs,
                    totalMs = elapsedMs(startedNs),
                    host = response.request.url.host,
                    redirected = response.priorResponse != null,
                    hedge = attempt.hedge
                )
            }
        } finally {
            traffic.flush()
        }
    }

    /**
     * 分片协程被取消（对冲落败、整次下载中止）时取消它的 Call
     *
     * 落败的请求常阻塞在 socket 读上，协程取消打断不了同步 IO；不取消 Call，
     * 整次下载要陪它等到读超时，对冲省下的时间又全搭进去
     */
    private suspend fun <T> cancelCallsWhenAbandoned(attemptJob: Job, calls: SliceCalls, block: () -> T): T =
        coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (attemptJob.isCancelled) calls.abandon()
                }
            }
            try {
                block()
            } finally {
                watcher.cancel()
            }
        }

    /**
     * @return 这次响应实际给出的区间
     *
     * 节点可以只给请求区间的开头一段（206 合法），顺序分块也接受；剩下的由调用方从实际结束处接着请求
     */
    private fun validateSliceResponse(session: Session, slice: ByteRangeSlice, response: Response): ByteRangeSlice {
        if (response.code != HTTP_PARTIAL_CONTENT) {
            throw ChunkRequestIOException(response.code, "HTTP ${response.code}")
        }
        val headers = response.headers.toMultimap()
        val range = try {
            AudioDownloadTransferPolicy.validatePartialContentRange(
                headers = headers,
                expectedStart = slice.start,
                bodyLength = response.body.contentLength()
            )
        } catch (error: IOException) {
            throw SliceIntegrityException(error.message ?: "非法 Content-Range")
        }
        if (range.total != session.job.totalBytes || range.length !in 1L..slice.length) {
            throw SliceIntegrityException(
                "分块区间与签名直链不符: range=${range.start}-${range.end}/${range.total}, " +
                    "expected=${slice.start}+${slice.length}/${session.job.totalBytes}"
            )
        }
        session.acceptLastModified(AudioDownloadTransferPolicy.responseHeaderValue(headers, "Last-Modified"))
        session.writeResumeMetadataOnce(headers)
        return ByteRangeSlice(range.start, range.length)
    }

    private fun readPieceBody(
        job: Spec,
        attempt: SliceAttempt,
        piece: ByteRangeSlice,
        response: Response,
        body: Buffer,
        attemptJob: Job,
        countTraffic: (Long) -> Unit
    ) {
        val source = response.body.source()
        val target = body.size + piece.length
        while (true) {
            ensureNotCancelled(job)
            if (!attemptJob.isActive) {
                throw CancellationException("parallel range slice abandoned")
            }
            // 最多多读一个字节，分得清正常结束和超长；不报长度的响应也不会无限往内存里堆
            val read = source.read(body, minOf(readBufferBytes, target + 1L - body.size))
            if (read == -1L) break
            countTraffic(read)
            if (body.size > target) {
                throw SliceIntegrityException("分块响应超出请求区间: start=${piece.start}, length=${piece.length}")
            }
            attempt.onBytes(read)
        }
        if (body.size != target) {
            throw IOException(
                "分块响应长度不匹配: expected=${piece.length}, actual=${piece.length - (target - body.size)}"
            )
        }
    }

    private fun ensureNotCancelled(job: Spec) {
        hooks.ensureDownloadNotCancelled(
            job.songId, job.songKey, job.destFile, job.batchSessionId, job.attemptId, job.operationId
        )
    }

    private fun syncDurable(output: FileOutputStream) {
        output.fd.sync()
    }

    private fun deleteWorkingFile(job: Spec, stage: String) {
        hooks.withWorkingFileMutation(job.songKey, stage, job.batchSessionId, job.attemptId, job.operationId) {
            hooks.deleteWorkingFile(job.destFile)
        }
    }

    /** 一个分片当前在用的 Call；分片放弃后新发的请求也会立刻取消 */
    private class SliceCalls {
        @Volatile
        private var current: Call? = null

        @Volatile
        private var abandoned = false

        fun attach(call: Call) {
            current = call
            if (abandoned) call.cancel()
        }

        fun abandon() {
            abandoned = true
            current?.cancel()
        }

        companion object {
            val capture = Interceptor { chain ->
                chain.request().tag(SliceCalls::class.java)?.attach(chain.call())
                chain.proceed(chain.request())
            }
        }
    }

    /** 分片首包和总耗时，用来区分慢在建连跳转还是慢在传输 */
    private class SliceTiming(
        val start: Long,
        val firstByteMs: Long,
        val totalMs: Long,
        val host: String,
        val redirected: Boolean,
        val hedge: Boolean
    )

    /** 一次并发下载的共享状态；进度和网络活动回调串行发出，保证 bytesRead 单调 */
    private inner class Session(val job: Spec) {
        // 排在最前：后面的拦截器可能直接给出响应、不再往下传
        val client: OkHttpClient = job.client.newBuilder()
            .apply { interceptors().add(0, SliceCalls.capture) }
            .build()
        val timings = ConcurrentLinkedQueue<SliceTiming>()
        private val received = AtomicLong(job.resumedBytes)
        private val durable = AtomicLong(job.resumedBytes)
        private val lastModified = AtomicReference(job.expectedLastModified?.trim()?.takeIf(String::isNotBlank))
        val metadataWritten = AtomicReference<Boolean?>(null)
        private val callbackLock = Any()
        private val metadataLock = Any()

        fun acceptLastModified(value: String?) {
            val actual = value?.trim()?.takeIf(String::isNotBlank) ?: return
            if (lastModified.compareAndSet(null, actual)) return
            if (lastModified.get() != actual) {
                // Last-Modified 由 lmt 生成，前后不一致说明边缘节点给的不是同一份文件
                throw SliceIntegrityException("分块响应 Last-Modified 不一致")
            }
        }

        fun writeResumeMetadataOnce(headers: Map<String, List<String>>) {
            if (metadataWritten.get() != null) return
            synchronized(metadataLock) {
                if (metadataWritten.get() != null) return
                metadataWritten.set(
                    hooks.withWorkingFileMutation(
                        job.songKey, "parallel_resume_metadata", job.batchSessionId, job.attemptId, job.operationId
                    ) {
                        AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
                            destFile = job.destFile,
                            requestUrl = job.request.url.toString(),
                            headers = withAcceptedLastModified(headers),
                            expectedContentLength = job.totalBytes
                        )
                    }
                )
            }
        }

        /** 响应没带 Last-Modified 时沿用已认下的值，免得续传指纹丢了它、下次认不出别的版本 */
        private fun withAcceptedLastModified(headers: Map<String, List<String>>): Map<String, List<String>> {
            val accepted = lastModified.get() ?: return headers
            if (AudioDownloadTransferPolicy.responseHeaderValue(headers, "Last-Modified") != null) return headers
            return headers + ("Last-Modified" to listOf(accepted))
        }

        fun onBytesReceived(read: Long) {
            received.addAndGet(read)
            publish()
        }

        fun markDurable(position: Long) {
            durable.set(position)
            publish()
        }

        fun describe(prefix: String): String {
            val doneSlices = timings.sortedBy { it.start }
            val elapsed = elapsedMs(job.startNs)
            val bytes = durable.get() - job.resumedBytes
            val sliceText = doneSlices.take(MAX_LOGGED_SLICES).joinToString(" ") { timing ->
                "${timing.firstByteMs}/${timing.totalMs}" + (if (timing.redirected) "r" else "") +
                    if (timing.hedge) "h" else ""
            } + if (doneSlices.size > MAX_LOGGED_SLICES) " …" else ""
            val hosts = doneSlices.groupingBy { it.host }.eachCount()
            return "$prefix: file=${job.destFile.name}, bytes=$bytes, elapsedMs=$elapsed, " +
                "kbps=${bytes * 8 / elapsed.coerceAtLeast(1L)}, slicesMs(首包/总)=[$sliceText], hosts=$hosts"
        }

        private fun publish() = synchronized(callbackLock) {
            hooks.markTransferNetworkActivity(job.operationId, job.attemptId, job.songKey, job.transferGeneration)
            // 先读刷盘位置：两个计数在锁外更新，反过来读可能报出刷盘数大于接收数
            val durableRead = durable.get()
            val bytesRead = received.get()
            val elapsedSec = ((System.nanoTime() - job.startNs) / 1_000_000_000.0).coerceAtLeast(0.001)
            hooks.publishProgress(
                DownloadProgress(
                    songKey = job.songKey,
                    songId = job.songId,
                    fileName = hooks.resolveVisibleDownloadFileName(job.displayFileName, job.destFile.name),
                    bytesRead = bytesRead,
                    totalBytes = job.totalBytes,
                    speedBytesPerSec = ((bytesRead - job.resumedBytes) / elapsedSec).toLong(),
                    attemptId = job.attemptId,
                    operationId = job.operationId,
                    transferGeneration = job.transferGeneration,
                    durableBytesRead = durableRead
                )
            )
        }
    }

    private companion object {
        const val LOG_TAG = "NERI-Downloader"
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val MAX_LOGGED_SLICES = 24

        fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L
    }
}

/**
 * 并发数取 Metrolist 下载的 4 路，块大小取 NewPipe 的 512KiB
 *
 * 块小一些，快连接才能多领几块、慢连接只拖住一小块；每路最多预领两块，内存上限仍是 4MiB
 */
internal const val YOUTUBE_DOWNLOAD_PARALLEL_SLICE_BYTES = 512L * 1024L
internal const val YOUTUBE_DOWNLOAD_PARALLEL_WORKERS = 4
internal const val YOUTUBE_DOWNLOAD_PARALLEL_WINDOW_PER_WORKER = 2

/** 经代理时首包常要 2~4 秒，至少等一个半秒再判断慢不慢 */
internal val YOUTUBE_DOWNLOAD_SLICE_HEDGING = SliceHedging(minDelayMs = 1_500L, tickMs = 250L)
