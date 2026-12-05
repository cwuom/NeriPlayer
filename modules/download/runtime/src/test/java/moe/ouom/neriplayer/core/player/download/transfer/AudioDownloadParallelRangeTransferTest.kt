package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.readWorkingResumeFingerprint
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDownloadParallelRangeTransferTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `signed googlevideo url without etag fetches ranges concurrently instead of one full response`() = runBlocking {
        val allWorkersInFlight = CountDownLatch(WORKERS)
        val firstBatchArrivedTogether = AtomicBoolean(true)
        val server = RangeServer(onRange = {
            allWorkersInFlight.countDown()
            // 串行实现也能靠逐个超时把计数减到零，必须看等待有没有超时
            if (!allWorkersInFlight.await(5, TimeUnit.SECONDS)) firstBatchArrivedTogether.set(false)
        })
        val hooks = RecordingTransferHooks()
        val workingFile = newWorkingFile()

        val summary = download(server, hooks, workingFile, SIGNED_URL)

        assertArrayEquals(BODY, workingFile.readBytes())
        assertEquals(DownloadedPayloadSummary(BODY.size.toLong(), BODY.size.toLong(), true), summary)
        assertTrue("首批分块应同时在途", firstBatchArrivedTogether.get())
        assertFalse("签名直链不应退回单个完整响应", server.requestedRanges.contains(null))
        assertEquals(listOf(0L, 1_024L, 2_048L, 3_072L, 4_096L), server.requestedStarts())
        val reported = hooks.progress.map { it.bytesRead }
        assertEquals(reported.sorted(), reported)
        assertTrue(hooks.progress.all { it.durableBytesRead!! <= it.bytesRead })
        assertEquals(BODY.size.toLong(), hooks.progress.last().durableBytesRead)
    }

    @Test
    fun `signed download resumes after the durable prefix when only the signature changed`() = runBlocking {
        val workingFile = newWorkingFile()
        workingFile.writeBytes(BODY.copyOf(2_048))
        AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
            destFile = workingFile,
            requestUrl = RENEWED_SIGNED_URL,
            headers = mapOf("Last-Modified" to listOf(LAST_MODIFIED)),
            expectedContentLength = BODY.size.toLong()
        )
        val server = RangeServer()

        download(server, RecordingTransferHooks(), workingFile, SIGNED_URL)

        assertArrayEquals(BODY, workingFile.readBytes())
        assertEquals(listOf(2_048L, 3_072L, 4_096L), server.requestedStarts())
    }

    @Test
    fun `slice whose total disagrees with clen restarts from a deleted working file`() = runBlocking {
        val workingFile = newWorkingFile()
        val server = RangeServer(totalFor = { start -> if (start == 2_048L) BODY.size + 1L else BODY.size.toLong() })

        val failure = captureFailure { download(server, RecordingTransferHooks(), workingFile, SIGNED_URL) }

        assertTrue(failure.toString(), failure is DownloadRangeRestartRequiredException)
        assertTrue(AudioDownloadTransferPolicy.shouldRetryTransientDownloadFailure(failure))
        assertFalse(workingFile.exists())
    }

    @Test
    fun `slice from a different media version restarts from a deleted working file`() = runBlocking {
        val workingFile = newWorkingFile()
        val server = RangeServer(lastModifiedFor = { start ->
            if (start == 3_072L) "Tue, 02 Jan 2024 00:00:00 GMT" else LAST_MODIFIED
        })

        val failure = captureFailure { download(server, RecordingTransferHooks(), workingFile, SIGNED_URL) }

        assertTrue(failure.toString(), failure is DownloadRangeRestartRequiredException)
        assertTrue(AudioDownloadTransferPolicy.shouldRetryTransientDownloadFailure(failure))
        assertFalse(workingFile.exists())
    }

    @Test
    fun `forbidden slice surfaces its status so the source can be refreshed`() = runBlocking {
        val workingFile = newWorkingFile()
        val server = RangeServer(statusFor = { start -> if (start == 2_048L) 403 else 206 })

        val failure = captureFailure { download(server, RecordingTransferHooks(), workingFile, SIGNED_URL) }

        assertEquals(403, (failure as ChunkRequestIOException).responseCode)
        assertTrue("已刷盘的前缀要留给续传", workingFile.exists())
    }

    @Test
    fun `unsatisfiable slice or oversized prefix restarts the transfer cleanly`() = runBlocking {
        val rangeFailureFile = newWorkingFile()
        val rangeFailure = captureFailure {
            download(RangeServer(statusFor = { 416 }), RecordingTransferHooks(), rangeFailureFile, SIGNED_URL)
        }
        assertTrue(rangeFailure.toString(), rangeFailure is DownloadRangeRestartRequiredException)
        assertFalse(rangeFailureFile.exists())

        val oversizedFile = File(tempFolder.newFolder("oversized"), "song.m4a.download")
        oversizedFile.writeBytes(BODY + ByteArray(16))
        AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
            destFile = oversizedFile,
            requestUrl = SIGNED_URL,
            headers = emptyMap(),
            expectedContentLength = BODY.size.toLong()
        )
        val server = RangeServer()
        val oversizedFailure = captureFailure {
            download(server, RecordingTransferHooks(), oversizedFile, SIGNED_URL)
        }
        assertTrue(oversizedFailure.toString(), oversizedFailure is DownloadRangeRestartRequiredException)
        assertFalse(oversizedFile.exists())
        assertTrue(server.requestedRanges.isEmpty())
    }

    @Test
    fun `a slice the node refuses at full length is fetched again in smaller ranges`() = runBlocking {
        // 顺序分块 416 时会把区间逐级减半到 128KiB，并发分块也要一样
        val body = ByteArray(300_000) { index -> (index % 239).toByte() }
        val server = RangeServer(body = body, maxRangeLength = 131_072L)
        val workingFile = newWorkingFile()

        download(server, RecordingTransferHooks(), workingFile, signedUrl(body.size), sliceBytes = 262_144L)

        assertArrayEquals(body, workingFile.readBytes())
        assertEquals(
            listOf(0L..262_143L, 0L..131_071L, 131_072L..262_143L, 262_144L..299_999L),
            server.requestedRanges.sortedWith(compareBy({ it!!.first }, { -it!!.last }))
        )
    }

    @Test
    fun `a node that serves only the head of a range is asked again for the rest`() = runBlocking {
        val server = RangeServer(maxServedLength = 300L)
        val workingFile = newWorkingFile()

        download(server, RecordingTransferHooks(), workingFile, SIGNED_URL)

        assertArrayEquals(BODY, workingFile.readBytes())
        // 首片 0-1023 只给了 300 字节，剩下的从实际结束处接着要
        assertEquals(
            listOf(0L..1_023L, 300L..1_023L, 600L..1_023L, 900L..1_023L),
            server.requestedRanges.filter { it!!.last == 1_023L }.sortedBy { it!!.first }
        )
    }

    @Test
    fun `an overlong slice without a length is cut off and restarts the transfer`() = runBlocking {
        val delivered = AtomicInteger()
        val server = RangeServer(overlongAt = 1_024L, overlongDelivered = delivered)
        val workingFile = newWorkingFile()

        val failure = captureFailure { download(server, RecordingTransferHooks(), workingFile, SIGNED_URL) }

        assertTrue(failure.toString(), failure is DownloadRangeRestartRequiredException)
        assertTrue("超长响应不能读到结束: delivered=${delivered.get()}", delivered.get() < OVERLONG_EXTRA_BYTES)
        assertFalse(workingFile.exists())
    }

    @Test
    fun `resume fingerprint keeps the accepted last modified when responses omit it`() = runBlocking {
        val workingFile = newWorkingFile()
        workingFile.writeBytes(BODY.copyOf(2_048))
        AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
            destFile = workingFile,
            requestUrl = RENEWED_SIGNED_URL,
            headers = mapOf("Last-Modified" to listOf(LAST_MODIFIED)),
            expectedContentLength = BODY.size.toLong()
        )
        val server = RangeServer(lastModifiedFor = { null })

        download(server, RecordingTransferHooks(), workingFile, SIGNED_URL)

        assertArrayEquals(BODY, workingFile.readBytes())
        assertEquals(LAST_MODIFIED, readWorkingResumeFingerprint(workingFile)?.lastModified)
    }

    @Test
    fun `a hedged slice cancels the call of the copy stuck in a blocking read`() = runBlocking {
        val stalledCallCancelled = AtomicBoolean(false)
        val server = RangeServer(stallFirstRequestAt = 0L, stalledCallCancelled = stalledCallCancelled)
        val workingFile = newWorkingFile()
        val startedNs = System.nanoTime()

        download(server, RecordingTransferHooks(), workingFile, SIGNED_URL, TEST_HEDGING)

        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        assertArrayEquals(BODY, workingFile.readBytes())
        assertTrue("落败请求的 Call 应被取消", stalledCallCancelled.get())
        // 不取消 Call 时要陪阻塞的读等满 STALL_MS
        assertTrue("elapsedMs=$elapsedMs", elapsedMs < STALL_MS / 2)
    }

    @Test
    fun `googlevideo url without lmt keeps the single full response fallback`() = runBlocking {
        // 顺序分块至少 128KiB，素材要比它大才会走到首片之后的判定
        val body = ByteArray(200_000) { index -> (index % 241).toByte() }
        val workingFile = newWorkingFile()
        val server = RangeServer(body = body)

        download(server, RecordingTransferHooks(), workingFile, UNVERSIONED_URL)

        assertArrayEquals(body, workingFile.readBytes())
        assertEquals(listOf(0L..131_071L, null), server.requestedRanges)
    }

    @Test
    fun `ordered slice window bounds in flight fetches and hands results over in order`() = runBlocking {
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val consumed = mutableListOf<Long>()

        fetchSlicesInOrder(
            slices = planRangeSlices(start = 0L, total = 10L, sliceBytes = 1L),
            workers = 3,
            fetch = { attempt ->
                maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                // 越靠后的分片越早完成，交付顺序仍要按偏移
                delay((10L - attempt.slice.start) * 5L)
                inFlight.decrementAndGet()
                attempt.slice.start
            },
            consume = { slice, value ->
                assertEquals(slice.start, value)
                consumed += value
            }
        )

        assertEquals((0L until 10L).toList(), consumed)
        assertTrue(maxInFlight.get().toString(), maxInFlight.get() in 2..3)
    }

    @Test
    fun `a lagging slice is fetched again on a spare connection and the faster copy wins`() = runBlocking {
        val delivered = AtomicInteger()
        val server = RangeServer(trickleFirstRequestAt = 0L, trickled = delivered)
        val hooks = RecordingTransferHooks()
        val workingFile = newWorkingFile()

        download(server, hooks, workingFile, SIGNED_URL, TEST_HEDGING)

        assertArrayEquals(BODY, workingFile.readBytes())
        assertEquals(listOf(0L, 0L, 1_024L, 2_048L, 3_072L, 4_096L), server.requestedStarts())
        assertTrue("慢连接应在拉完前被取消: delivered=${delivered.get()}", delivered.get() < 1_024)
        val reported = hooks.progress.map { it.bytesRead }
        assertEquals(reported.sorted(), reported)
        assertTrue("两份副本的进度不能叠加", reported.all { it <= BODY.size })
    }

    @Test
    fun `a failed copy is ignored while the other copy of the same slice is still running`() = runBlocking {
        val hedgeStarted = CompletableDeferred<Unit>()
        val consumed = mutableListOf<String>()

        fetchSlicesInOrder(
            slices = planRangeSlices(start = 0L, total = 3L, sliceBytes = 1L),
            workers = 2,
            fetch = { attempt ->
                when {
                    attempt.slice.start != 0L -> "fast-${attempt.slice.start}"
                    attempt.hedge -> {
                        hedgeStarted.complete(Unit)
                        delay(50L)
                        "hedge"
                    }
                    else -> {
                        hedgeStarted.await()
                        throw IOException("connection reset")
                    }
                }
            },
            consume = { _, value -> consumed += value },
            hedging = SliceHedging(minDelayMs = 10L, tickMs = 5L)
        )

        assertEquals(listOf("hedge", "fast-1", "fast-2"), consumed)
    }

    @Test
    fun `free connections keep claiming slices past a slow head up to the window`() = runBlocking {
        val headDone = AtomicBoolean(false)
        val claimedWhileHeadRuns = CopyOnWriteArrayList<Long>()

        fetchSlicesInOrder(
            slices = planRangeSlices(start = 0L, total = 6L, sliceBytes = 1L),
            workers = 2,
            fetch = { attempt ->
                if (attempt.slice.start == 0L) {
                    delay(200L)
                    headDone.set(true)
                } else if (!headDone.get()) {
                    claimedWhileHeadRuns += attempt.slice.start
                }
                attempt.slice.start
            },
            consume = { _, _ -> },
            windowSlices = 4
        )

        // 队首没交付前最多领到窗口末尾，不会无限预读
        assertEquals(listOf(1L, 2L, 3L), claimedWhileHeadRuns.sorted())
    }

    @Test
    fun `when every copy of a slice fails the earliest failure is reported`() = runBlocking {
        val hedgeStarted = CompletableDeferred<Unit>()

        val failure = captureFailure {
            fetchSlicesInOrder(
                slices = planRangeSlices(start = 0L, total = 2L, sliceBytes = 1L),
                workers = 2,
                fetch = { attempt ->
                    when {
                        attempt.slice.start != 0L -> 1
                        attempt.hedge -> {
                            hedgeStarted.complete(Unit)
                            delay(50L)
                            throw ChunkRequestIOException(404, "HTTP 404")
                        }
                        else -> {
                            hedgeStarted.await()
                            throw ChunkRequestIOException(403, "HTTP 403")
                        }
                    }
                },
                consume = { _, _ -> },
                hedging = SliceHedging(minDelayMs = 10L, tickMs = 5L)
            )
        }

        // 403 才会让调用方刷新直链，不能被后到的 404 盖掉
        assertEquals(403, (failure as ChunkRequestIOException).responseCode)
        assertEquals(listOf(404), failure.suppressed.map { (it as ChunkRequestIOException).responseCode })
    }

    @Test
    fun `scheduler without hedging still collects a slice when it is woken inside the fetch coroutine`() =
        runBlocking {
            val consumed = mutableListOf<Long>()

            // Unconfined 让唤醒当场在 fetch 协程里续上调度，正好落在 Job 完成之前
            withTimeout(5_000L) {
                withContext(Dispatchers.Unconfined) {
                    fetchSlicesInOrder(
                        slices = planRangeSlices(start = 0L, total = 3L, sliceBytes = 1L),
                        workers = 2,
                        fetch = { attempt -> attempt.slice.start },
                        consume = { _, value -> consumed += value }
                    )
                }
            }

            assertEquals(listOf(0L, 1L, 2L), consumed)
        }

    @Test
    fun `a cancelled copy that has not exited yet still holds its connection`() = runBlocking {
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()

        fetchSlicesInOrder(
            slices = planRangeSlices(start = 0L, total = 6L, sliceBytes = 1L),
            workers = 2,
            fetch = { attempt ->
                maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                try {
                    if (attempt.slice.start == 0L && !attempt.hedge) {
                        // 阻塞在 socket 读上的请求取消后还要一会儿才退出
                        withContext(NonCancellable) { delay(300L) }
                    } else {
                        delay(20L)
                    }
                    attempt.slice.start
                } finally {
                    inFlight.decrementAndGet()
                }
            },
            consume = { _, _ -> },
            hedging = SliceHedging(minDelayMs = 10L, tickMs = 5L)
        )

        assertEquals(2, maxInFlight.get())
    }

    @Test
    fun `a short tail slice alone is not a baseline for hedging`() = runBlocking {
        val hedges = AtomicInteger()

        fetchSlicesInOrder(
            slices = listOf(ByteRangeSlice(0L, 1_024L), ByteRangeSlice(1_024L, 16L)),
            workers = 2,
            fetch = { attempt ->
                if (attempt.hedge) hedges.incrementAndGet()
                // 末尾短片几乎立刻拉完，整片按正常速度要 200ms
                if (attempt.slice.start == 0L) delay(200L)
                attempt.slice.start
            },
            consume = { _, _ -> },
            hedging = SliceHedging(minDelayMs = 10L, tickMs = 5L)
        )

        assertEquals(0, hedges.get())
    }

    @Test
    fun `hedging waits for a clearly slower connection measured against finished slices`() {
        val sliceLength = 1_048_576L
        // 手机实测: 其余分片约 6 秒拉完，最慢那条 23KB/s，要 47 秒
        assertTrue(shouldHedgeSlice(sliceLength, 6_000L, 92_000L, 4_000L, 6_000L, 1_500L))
        // 速度正常、只是首包慢的分片不重拉
        assertFalse(shouldHedgeSlice(sliceLength, 6_000L, 900_000L, 3_000L, 6_000L, 1_500L))
        // 还没到典型耗时，或不到最短等待
        assertFalse(shouldHedgeSlice(sliceLength, 5_000L, 10_000L, 3_000L, 6_000L, 1_500L))
        assertFalse(shouldHedgeSlice(sliceLength, 1_000L, 1_000L, 900L, 10L, 1_500L))
        // 一个字节都没收到时按已等待时长判断
        assertFalse(shouldHedgeSlice(sliceLength, 8_000L, 0L, null, 6_000L, 1_500L))
        assertTrue(shouldHedgeSlice(sliceLength, 12_000L, 0L, null, 6_000L, 1_500L))
    }

    @Test
    fun `slice plan covers the remaining bytes with a short tail`() {
        assertEquals(
            listOf(ByteRangeSlice(1_000L, 1_024L), ByteRangeSlice(2_024L, 476L)),
            planRangeSlices(start = 1_000L, total = 2_500L, sliceBytes = 1_024L)
        )
        assertTrue(planRangeSlices(start = 2_500L, total = 2_500L, sliceBytes = 1_024L).isEmpty())
    }

    @Test
    fun `slice plan for an absurd clen is computed on demand`() {
        val total = 9L * 1024L * 1024L * 1024L * 1024L + 7L
        val plan = planRangeSlices(start = 0L, total = total, sliceBytes = 512L * 1024L)

        assertEquals(18_874_369, plan.size)
        assertEquals(ByteRangeSlice(total - 7L, 7L), plan.last())
    }

    private fun newWorkingFile(): File = File(tempFolder.newFolder(), "song.m4a.download")

    private suspend fun download(
        server: RangeServer,
        hooks: RecordingTransferHooks,
        workingFile: File,
        url: String,
        hedging: SliceHedging? = YOUTUBE_DOWNLOAD_SLICE_HEDGING,
        sliceBytes: Long = 1_024L
    ): DownloadedPayloadSummary {
        val transfer = AudioDownloadFileTransfer(
            hooks = hooks,
            readBufferBytes = 512L,
            preferredChunkSizeBytes = 1_024L,
            parallelSliceBytes = sliceBytes,
            parallelWorkers = WORKERS,
            parallelHedging = hedging
        )
        return transfer.download(
            client = OkHttpClient.Builder().addInterceptor(server).build(),
            request = Request.Builder().url(url).build(),
            destFile = workingFile,
            displayFileName = "song.m4a",
            songId = 1L,
            songKey = "song-key"
        )
    }

    private suspend fun captureFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Throwable) {
            return error
        }
        throw AssertionError("expected the transfer to fail")
    }

    /** 按 Range 切 BODY 的假 googlevideo：和真实服务一样不带 ETag，只带由 lmt 生成的 Last-Modified */
    private class RangeServer(
        private val body: ByteArray = BODY,
        private val onRange: () -> Unit = {},
        private val statusFor: (Long) -> Int = { 206 },
        private val totalFor: (Long) -> Long = { body.size.toLong() },
        private val lastModifiedFor: (Long) -> String? = { LAST_MODIFIED },
        private val trickleFirstRequestAt: Long? = null,
        private val trickled: AtomicInteger = AtomicInteger(),
        private val maxRangeLength: Long? = null,
        private val overlongAt: Long? = null,
        private val overlongDelivered: AtomicInteger = AtomicInteger(),
        private val stallFirstRequestAt: Long? = null,
        private val stalledCallCancelled: AtomicBoolean = AtomicBoolean(false),
        private val maxServedLength: Long? = null
    ) : Interceptor {
        val requestedRanges = CopyOnWriteArrayList<LongRange?>()
        private val requestsByStart = ConcurrentHashMap<Long, AtomicInteger>()

        fun requestedStarts(): List<Long> = requestedRanges.map { range -> range!!.first }.sorted()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val range = request.header("Range")?.removePrefix("bytes=")?.split('-')?.let { (start, end) ->
                start.toLong()..end.toLong()
            }
            requestedRanges += range
            val builder = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
            lastModifiedFor(range?.first ?: 0L)?.let { builder.header("Last-Modified", it) }
            if (range == null) {
                return builder.code(200).message("OK").body(body.toResponseBody(AUDIO)).build()
            }
            onRange()
            val tooLong = maxRangeLength != null && range.last - range.first + 1L > maxRangeLength
            val status = if (tooLong) 416 else statusFor(range.first)
            if (status != 206) {
                return builder.code(status).message("Error").body(ByteArray(0).toResponseBody(AUDIO)).build()
            }
            val end = minOf(range.last, body.size - 1L, range.first + (maxServedLength ?: Long.MAX_VALUE / 2) - 1L)
            val payload = body.copyOfRange(range.first.toInt(), end.toInt() + 1)
            val attempt = requestsByStart.computeIfAbsent(range.first) { AtomicInteger() }.incrementAndGet()
            val responseBody: ResponseBody = when {
                range.first == trickleFirstRequestAt && attempt == 1 ->
                    TricklingSource(payload, trickled).buffer().asResponseBody(AUDIO, payload.size.toLong())
                range.first == stallFirstRequestAt && attempt == 1 ->
                    StalledSource(chain.call(), stalledCallCancelled).buffer()
                        .asResponseBody(AUDIO, payload.size.toLong())
                // 不报长度、内容又比请求长：只有读的一方自己设上限
                range.first == overlongAt ->
                    CountingSource(payload + ByteArray(OVERLONG_EXTRA_BYTES), overlongDelivered).buffer()
                        .asResponseBody(AUDIO, -1L)
                else -> payload.toResponseBody(AUDIO)
            }
            return builder.code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes ${range.first}-$end/${totalFor(range.first)}")
                .body(responseBody)
                .build()
        }
    }

    /** 模拟被限速的那条连接：每 20ms 只给 16 字节 */
    private class TricklingSource(private val data: ByteArray, private val delivered: AtomicInteger) : Source {
        private var position = 0

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (position >= data.size) return -1L
            Thread.sleep(20L)
            val count = minOf(16L, byteCount, (data.size - position).toLong()).toInt()
            sink.write(data, position, count)
            position += count
            delivered.addAndGet(count)
            return count.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }

    /** 一个字节都不给、一直阻塞到 Call 被取消；模拟卡在 socket 读上的连接 */
    private class StalledSource(private val call: Call, private val cancelled: AtomicBoolean) : Source {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val deadline = System.nanoTime() + STALL_MS * 1_000_000L
            while (System.nanoTime() < deadline) {
                if (call.isCanceled()) {
                    cancelled.set(true)
                    throw IOException("Canceled")
                }
                Thread.sleep(5L)
            }
            throw IOException("read timed out")
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }

    private class CountingSource(private val data: ByteArray, private val delivered: AtomicInteger) : Source {
        private var position = 0

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (position >= data.size) return -1L
            val count = minOf(byteCount, (data.size - position).toLong()).toInt()
            sink.write(data, position, count)
            position += count
            delivered.addAndGet(count)
            return count.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }

    private companion object {
        const val WORKERS = 4
        const val STALL_MS = 10_000L
        const val OVERLONG_EXTRA_BYTES = 4 * 1024 * 1024
        val TEST_HEDGING = SliceHedging(minDelayMs = 100L, tickMs = 10L)
        val BODY = ByteArray(4_500) { index -> (index % 251).toByte() }
        val AUDIO = "audio/mp4".toMediaType()
        const val LAST_MODIFIED = "Mon, 01 Jan 2024 00:00:00 GMT"
        const val SIGNED_URL = "https://rr1---sn-test.googlevideo.com/videoplayback" +
            "?expire=2000&id=track&itag=140&source=youtube&lmt=1704067200000000&clen=4500&sig=current"
        const val RENEWED_SIGNED_URL = "https://rr1---sn-test.googlevideo.com/videoplayback" +
            "?expire=1000&id=track&itag=140&source=youtube&lmt=1704067200000000&clen=4500&sig=previous"
        fun signedUrl(clen: Int) = "https://rr1---sn-test.googlevideo.com/videoplayback" +
            "?expire=2000&id=track&itag=140&source=youtube&lmt=1704067200000000&clen=$clen&sig=current"
        const val UNVERSIONED_URL = "https://rr1---sn-test.googlevideo.com/videoplayback" +
            "?expire=2000&id=track&itag=140&source=youtube&clen=200000&sig=current"
    }
}
