package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceGuard
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.network.http.RedirectTargetReuseInterceptor.FreshRedirectRoute
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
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
            IOException(error.message, error)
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
        val job = session.job
        val slice = attempt.slice
        val coroutineJob = currentCoroutineContext()[Job]
        if (attempt.hedge) {
            NPLogger.d(LOG_TAG, "并发分块对冲: file=${job.destFile.name}, start=${slice.start}, length=${slice.length}")
        }
        val rangeRequest = AudioDownloadTransferPolicy.buildChunkResumeRequest(
            request = job.request,
            start = slice.start,
            length = slice.length,
            fingerprint = null
        )
        // 实测同一节点上的对冲连接一样慢，让调度节点重新分配才有机会换到快的节点
        val sliceRequest = if (attempt.hedge) {
            rangeRequest.newBuilder().tag(FreshRedirectRoute::class.java, FreshRedirectRoute).build()
        } else {
            rangeRequest
        }
        val traffic = hooks.newTrafficAccumulator()
        val startedNs = System.nanoTime()
        try {
            return hooks.executeTrackedCall(job.client, sliceRequest, job.songKey, job.operationId) { response ->
                val firstByteMs = elapsedMs(startedNs)
                validateSliceResponse(session, slice, response)
                readSliceBody(job, attempt, response, coroutineJob) { read -> traffic.add(read) }.also {
                    session.timings += SliceTiming(
                        start = slice.start,
                        firstByteMs = firstByteMs,
                        totalMs = elapsedMs(startedNs),
                        host = response.request.url.host,
                        redirected = response.priorResponse != null,
                        hedge = attempt.hedge
                    )
                }
            }
        } finally {
            traffic.flush()
        }
    }

    private fun validateSliceResponse(session: Session, slice: ByteRangeSlice, response: Response) {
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
        if (range.total != session.job.totalBytes || range.length != slice.length) {
            throw SliceIntegrityException(
                "分块区间与签名直链不符: range=${range.start}-${range.end}/${range.total}, " +
                    "expected=${slice.start}+${slice.length}/${session.job.totalBytes}"
            )
        }
        session.acceptLastModified(AudioDownloadTransferPolicy.responseHeaderValue(headers, "Last-Modified"))
        session.writeResumeMetadataOnce(headers)
    }

    private fun readSliceBody(
        job: Spec,
        attempt: SliceAttempt,
        response: Response,
        coroutineJob: Job?,
        countTraffic: (Long) -> Unit
    ): Buffer {
        val slice = attempt.slice
        val source = response.body.source()
        val body = Buffer()
        while (true) {
            ensureNotCancelled(job)
            if (coroutineJob?.isActive == false) {
                throw CancellationException("parallel range slice abandoned")
            }
            val read = source.read(body, readBufferBytes)
            if (read == -1L) break
            countTraffic(read)
            attempt.onBytes(read)
        }
        if (body.size != slice.length) {
            throw IOException("分块响应长度不匹配: expected=${slice.length}, actual=${body.size}")
        }
        return body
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
                            headers = headers,
                            expectedContentLength = job.totalBytes
                        )
                    }
                )
            }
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
                    durableBytesRead = durable.get()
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
