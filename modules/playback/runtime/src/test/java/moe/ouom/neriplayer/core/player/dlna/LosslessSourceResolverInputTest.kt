package moe.ouom.neriplayer.core.player.dlna

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourceResolver
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDeviceOptions
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class LosslessSourceResolverInputTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()
    private val preparations = ConcurrentLinkedQueue<LosslessSourceResolver.ResolutionOutcome.Ready>()

    private val context by lazy {
        object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getCacheDir(): File = temporaryFolder.root
        }
    }

    @After
    fun releasePreparations() {
        preparations.forEach { it.close() }
    }

    @Test
    fun oversizedContentCoverStopsReadingAtTheLimitAndClosesTheStream() = runBlocking {
        val coverUri = Uri.parse("content://dlna.input.test/oversized-cover")
        val stream = CountingInputStream(COVER_LIMIT + 64 * 1024)
        shadowOf(context.contentResolver).registerInputStreamSupplier(coverUri) { stream }

        val ready = prepare(resolver(), audioFile().absolutePath, coverUri.toString())

        assertNull(ready.coverBytes)
        assertTrue("cover reads must stop near 8 MiB, read ${stream.bytesRead}", stream.bytesRead <= COVER_LIMIT + 8192)
        assertTrue(stream.closed)
    }

    @Test
    fun oversizedHttpCoverWithUnknownLengthStopsReadingAndClosesTheBody() = runBlocking {
        val stream = CountingInputStream(COVER_LIMIT + 64 * 1024)
        val ready = prepare(resolver(httpClient(stream, -1L)), audioFile().absolutePath, HTTP_COVER)

        assertNull(ready.coverBytes)
        assertTrue("unknown-length cover must be bounded, read ${stream.bytesRead}", stream.bytesRead <= COVER_LIMIT + 8192)
        assertTrue(stream.closed)
    }

    @Test
    fun oversizedHttpCoverWithDeclaredLengthIsRejectedBeforeReading() = runBlocking {
        val stream = CountingInputStream(COVER_LIMIT + 64 * 1024)
        val ready = prepare(
            resolver(httpClient(stream, (COVER_LIMIT + 64 * 1024).toLong())),
            audioFile().absolutePath,
            HTTP_COVER
        )

        assertNull(ready.coverBytes)
        assertEquals(0, stream.bytesRead)
        assertTrue(stream.closed)
    }

    @Test
    fun smallPngCoversRemainAvailableFromFileContentAndHttp() = runBlocking {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a1ZkAAAAASUVORK5CYII="
        )
        val file = temporaryFolder.newFile("cover.png").apply { writeBytes(png) }
        val content = Uri.parse("content://dlna.input.test/small-cover")
        shadowOf(context.contentResolver).registerInputStreamSupplier(content) { ByteArrayInputStream(png) }
        val audio = audioFile().absolutePath

        listOf(file.absolutePath, Uri.fromFile(file).toString(), content.toString()).forEach { reference ->
            assertArrayEquals(png, prepare(resolver(), audio, reference).coverBytes)
        }
        assertArrayEquals(
            png,
            prepare(resolver(httpClient(ByteArrayInputStream(png), png.size.toLong())), audio, HTTP_COVER).coverBytes
        )
    }

    @Test
    fun sameContentUriReadsUpdatedBytesWithoutChangingTheEarlierSnapshot() = runBlocking {
        val sourceUri = Uri.parse("content://dlna.input.test/audio")
        var bytes = "audio-take-A".toByteArray()
        shadowOf(context.contentResolver).registerInputStreamSupplier(sourceUri) { ByteArrayInputStream(bytes) }
        val resolver = resolver()
        val first = prepare(resolver, sourceUri.toString()).streamFile()

        bytes = "audio-take-B".toByteArray()
        val second = prepare(resolver, sourceUri.toString()).streamFile()

        assertEquals("audio-take-B", second.readText())
        assertEquals("audio-take-A", first.readText())
        assertNotEquals(first, second)
    }

    @Test
    fun concurrentContentPreparationsKeepTheirOwnImmutableBytes() = runBlocking {
        val sourceUri = Uri.parse("content://dlna.input.test/concurrent-audio")
        val firstOpened = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val opens = AtomicInteger()
        shadowOf(context.contentResolver).registerInputStreamSupplier(sourceUri) {
            if (opens.getAndIncrement() == 0) {
                object : ByteArrayInputStream("audio-take-A".toByteArray()) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        firstOpened.countDown()
                        check(releaseFirst.await(10, TimeUnit.SECONDS)) { "first preparation was not released" }
                        return super.read(buffer, offset, length)
                    }
                }
            } else ByteArrayInputStream("audio-take-B".toByteArray())
        }
        val resolver = resolver()
        val first = async(Dispatchers.IO) { prepare(resolver, sourceUri.toString()) }
        try {
            assertTrue(firstOpened.await(10, TimeUnit.SECONDS))
            val second = prepare(resolver, sourceUri.toString()).streamFile()
            releaseFirst.countDown()
            val firstFile = first.await().streamFile()

            assertEquals("audio-take-A", firstFile.readText())
            assertEquals("audio-take-B", second.readText())
            assertNotEquals(firstFile, second)
            assertTrue(stagingFiles().none { it.extension == "tmp" })
        } finally {
            releaseFirst.countDown()
            first.cancel()
        }
    }

    @Test
    fun cachePressureKeepsContentSnapshotThroughCoverLoadingAndRegistrationHandoff() = runBlocking {
        val sourceUri = Uri.parse("content://dlna.input.test/pressure-audio")
        val otherSourceUri = Uri.parse("content://dlna.input.test/other-pressure-audio")
        val coverUri = Uri.parse("content://dlna.input.test/blocked-cover")
        val coverOpened = CountDownLatch(1)
        val releaseCover = CountDownLatch(1)
        shadowOf(context.contentResolver).registerInputStreamSupplier(sourceUri) {
            ByteArrayInputStream("audio-take-A".toByteArray())
        }
        shadowOf(context.contentResolver).registerInputStreamSupplier(otherSourceUri) {
            ByteArrayInputStream("audio-take-B".toByteArray())
        }
        shadowOf(context.contentResolver).registerInputStreamSupplier(coverUri) {
            object : ByteArrayInputStream(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    coverOpened.countDown()
                    check(releaseCover.await(10, TimeUnit.SECONDS)) { "cover loading was not released" }
                    return super.read(buffer, offset, length)
                }
            }
        }
        val staging = File(temporaryFolder.root, "dlna_staging").apply { mkdirs() }
        val active = File(staging, "active.audio")
        RandomAccessFile(active, "rw").use { it.setLength(512L * 1024 * 1024) }
        active.setLastModified(1L)
        val resolver = resolver().apply { pinnedPathsProvider = { setOf(active.absolutePath) } }
        val first = async(Dispatchers.IO) { prepare(resolver, sourceUri.toString(), coverUri.toString()) }
        try {
            assertTrue(coverOpened.await(10, TimeUnit.SECONDS))
            prepare(resolver, otherSourceUri.toString())
            releaseCover.countDown()
            val firstFile = first.await().streamFile()

            assertTrue("an in-flight content snapshot must survive cache pressure", firstFile.isFile)
            prepare(resolver, otherSourceUri.toString())
            assertTrue("a ready snapshot must survive until registration accepts ownership", firstFile.isFile)
            assertEquals("audio-take-A", firstFile.readText())
        } finally {
            releaseCover.countDown()
            first.cancel()
        }
    }

    @Test
    fun sharedContentSnapshotStaysPinnedUntilEveryPreparationIsClosed() = runBlocking {
        val source = Uri.parse("content://dlna.input.test/shared-audio")
        val other = Uri.parse("content://dlna.input.test/eviction-audio")
        shadowOf(context.contentResolver).registerInputStreamSupplier(source) { ByteArrayInputStream("audio-take-A".toByteArray()) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(other) { ByteArrayInputStream("audio-take-B".toByteArray()) }
        val resolver = resolver()
        pinFullCache(resolver)
        val first = prepare(resolver, source.toString())
        val second = prepare(resolver, source.toString())
        val sharedFile = second.streamFile()
        assertEquals(first.streamFile(), sharedFile)

        first.close()
        first.close()
        prepare(resolver, other.toString()).close()
        assertTrue("closing one owner must keep another owner's snapshot", sharedFile.isFile)

        second.close()
        prepare(resolver, other.toString()).close()
        assertTrue("a snapshot with no owners must be evictable", !sharedFile.exists())
    }

    @Test
    fun activeHandoffCannotRaceAnEarlierEvictionPinSnapshot() = runBlocking {
        val source = Uri.parse("content://dlna.input.test/handoff-audio")
        val other = Uri.parse("content://dlna.input.test/handoff-pressure-audio")
        shadowOf(context.contentResolver).registerInputStreamSupplier(source) { ByteArrayInputStream("audio-take-A".toByteArray()) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(other) { ByteArrayInputStream("audio-take-B".toByteArray()) }
        val resolver = resolver()
        pinFullCache(resolver)
        val ready = prepare(resolver, source.toString())
        val sourceFile = ready.streamFile()
        val active = stagingFiles().single { it.name == "active.audio" }
        val activePins = AtomicReference(setOf(active.absolutePath))
        val captureOnce = AtomicBoolean(true)
        val providerCaptured = CountDownLatch(1)
        val releaseProvider = CountDownLatch(1)
        val handoffStarted = CountDownLatch(1)
        val handoffClosed = CountDownLatch(1)
        val closeFailure = AtomicReference<Throwable?>()
        resolver.pinnedPathsProvider = {
            val snapshot = activePins.get()
            if (captureOnce.compareAndSet(true, false)) {
                providerCaptured.countDown()
                check(releaseProvider.await(10, TimeUnit.SECONDS)) { "eviction pin snapshot was not released" }
            }
            snapshot
        }
        val eviction = async(Dispatchers.IO) { prepare(resolver, other.toString()) }
        val handoff = Thread({
            try {
                activePins.set(activePins.get() + sourceFile.absolutePath)
                handoffStarted.countDown()
                ready.close()
            } catch (error: Throwable) {
                closeFailure.set(error)
            } finally {
                handoffClosed.countDown()
            }
        }, "DlnaLeaseHandoffTest")
        try {
            assertTrue(providerCaptured.await(10, TimeUnit.SECONDS))
            handoff.start()
            assertTrue(handoffStarted.await(10, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            // 等 close 完成或阻塞在淘汰锁上，随后才让旧快照继续，不用时间延迟决定交错顺序
            while (handoffClosed.count > 0 && handoff.state != Thread.State.BLOCKED) {
                check(System.nanoTime() < deadline) { "handoff did not settle" }
                Thread.yield()
            }
            releaseProvider.countDown()
            eviction.await().close()
            handoff.join(10_000L)

            assertTrue(handoffClosed.count == 0L)
            assertNull(closeFailure.get())
            assertTrue("active publication must overlap preparation ownership", sourceFile.isFile)
            assertEquals("audio-take-A", sourceFile.readText())
        } finally {
            releaseProvider.countDown()
            eviction.cancel()
            if (handoff.state != Thread.State.NEW) handoff.join(10_000L)
        }
    }

    @Test
    fun cancelledResultHandoffReleasesThePreparationPin() = runBlocking {
        val source = Uri.parse("content://dlna.input.test/cancelled-audio")
        val cover = Uri.parse("content://dlna.input.test/cancelled-cover")
        val other = Uri.parse("content://dlna.input.test/after-cancellation")
        val coverOpened = CountDownLatch(1)
        val releaseCover = CountDownLatch(1)
        shadowOf(context.contentResolver).registerInputStreamSupplier(source) { ByteArrayInputStream("audio-take-A".toByteArray()) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(other) { ByteArrayInputStream("audio-take-B".toByteArray()) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(cover) {
            object : ByteArrayInputStream(ByteArray(0)) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    coverOpened.countDown()
                    check(releaseCover.await(10, TimeUnit.SECONDS)) { "cancelled cover was not released" }
                    return super.read(buffer, offset, length)
                }
            }
        }
        val resolver = resolver()
        pinFullCache(resolver)
        val first = async(Dispatchers.IO) { prepare(resolver, source.toString(), cover.toString()) }
        try {
            assertTrue(coverOpened.await(10, TimeUnit.SECONDS))
            val sourceFile = stagingFiles().single { it.name.startsWith("local_") && it.extension == "audio" }
            first.cancel()
            releaseCover.countDown()
            first.join()

            prepare(resolver, other.toString()).close()
            assertTrue("cancelled handoff must not retain its cached source forever", !sourceFile.exists())
        } finally {
            releaseCover.countDown()
            first.cancel()
        }
    }

    @Test
    fun blockedPreparationReleasesItsCachedSource() = runBlocking {
        val source = Uri.parse("content://dlna.input.test/blocked-audio")
        val other = Uri.parse("content://dlna.input.test/after-blocked-audio")
        shadowOf(context.contentResolver).registerInputStreamSupplier(source) { ByteArrayInputStream("audio-take-A".toByteArray()) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(other) { ByteArrayInputStream("audio-take-B".toByteArray()) }
        val resolver = resolver()
        pinFullCache(resolver)

        val outcome = prepareOutcome(resolver, source.toString(), options = DlnaDeviceOptions(strictLosslessMode = true))
        assertTrue(outcome is LosslessSourceResolver.ResolutionOutcome.Blocked)
        val sourceFile = stagingFiles().single { it.name.startsWith("local_") && it.extension == "audio" }
        prepare(resolver, other.toString()).close()
        assertTrue("blocked preparation must release its source pin", !sourceFile.exists())
    }

    @Test
    fun taggedStreamsKeepIndependentFilesUntilTheirOwnUnregistration() = runBlocking {
        val source = Uri.parse("content://dlna.input.test/tagged-audio")
        val other = Uri.parse("content://dlna.input.test/tagged-pressure-audio")
        val mp3 = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64) + ByteArray(128)
        shadowOf(context.contentResolver).registerInputStreamSupplier(source) { ByteArrayInputStream(mp3) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(other) { ByteArrayInputStream("audio-take-B".toByteArray()) }
        val resolver = resolver()
        pinFullCache(resolver)
        val options = DlnaDeviceOptions(wavEmbedId3Enabled = true)
        val first = prepare(resolver, source.toString(), options = options)
        val second = prepare(resolver, source.toString(), options = options)
        val secondFile = second.streamFile()
        assertTrue(second.streamContent.ephemeralFileToDeleteOnUnregister != null)
        prepare(resolver, other.toString()).close()
        assertTrue("derived stream files must be pinned through handoff", secondFile.isFile)

        val server = DlnaMediaServer()
        val firstPath = server.registerStream(first.streamExtension, first.streamContent)
        val secondPath = server.registerStream(second.streamExtension, second.streamContent)
        try {
            server.unregisterStream(firstPath)
            assertTrue("unregistering another preparation must not delete this stream", secondFile.isFile)
        } finally {
            server.unregisterStream(secondPath)
            server.stop()
        }
    }

    /** 同一视频的两首歌都没写明分 P 时算同一首，下载好的临时文件不能混用 */
    @Test
    fun partsOfOneBilibiliVideoKeepTheirOwnDownloads() = runBlocking {
        val requests = AtomicInteger()
        val resolver = resolver(OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(chain.request().url.encodedPath.toResponseBody("audio/mp4".toMediaType())).build()
        }.build())
        val whole = SongItem(8L, "Whole concert", "UP", "Bilibili", 0L, 1_000L, null, channelId = "bilibili", audioId = "8")

        // 两个分 P 的音频规格一样，只看规格分不开
        suspend fun download(url: String, song: SongItem) =
            prepare(resolver, url, song = song, representation = "30280|high|audio/mp4|192").streamFile()

        val first = download("https://media.example.test/part-1", whole)
        val second = download("https://media.example.test/part-2", whole.copy(name = "Chorus"))

        assertEquals("/part-1", first.readText())
        assertEquals("/part-2", second.readText())
        assertEquals(first, download("https://mirror.example.test/new-address", whole))
        assertEquals("a finished download is reused for the same song", 2, requests.get())
    }

    private fun pinFullCache(resolver: LosslessSourceResolver) {
        val staging = File(temporaryFolder.root, "dlna_staging").apply { mkdirs() }
        val active = File(staging, "active.audio")
        RandomAccessFile(active, "rw").use { it.setLength(512L * 1024 * 1024) }
        active.setLastModified(1L)
        resolver.pinnedPathsProvider = { setOf(active.absolutePath) }
    }

    private fun resolver(client: OkHttpClient = OkHttpClient()) = LosslessSourceResolver(
        context = context,
        okHttpClient = client,
        biliCookieHeaderProvider = { "" },
        getLocalizedString = { resId, _ -> "resource-$resId" }
    )

    private suspend fun prepare(
        resolver: LosslessSourceResolver,
        audioReference: String,
        coverReference: String? = null,
        options: DlnaDeviceOptions = DlnaDeviceOptions(),
        song: SongItem = track(coverReference),
        representation: String? = null
    ): LosslessSourceResolver.ResolutionOutcome.Ready {
        val outcome = prepareOutcome(resolver, audioReference, coverReference, options, song, representation)
        assertTrue("expected ready media, got $outcome", outcome is LosslessSourceResolver.ResolutionOutcome.Ready)
        return (outcome as LosslessSourceResolver.ResolutionOutcome.Ready).also { preparations.add(it) }
    }

    private suspend fun prepareOutcome(
        resolver: LosslessSourceResolver,
        audioReference: String,
        coverReference: String? = null,
        options: DlnaDeviceOptions = DlnaDeviceOptions(),
        song: SongItem = track(coverReference),
        representation: String? = null
    ): LosslessSourceResolver.ResolutionOutcome = resolver.prepareForCast(
            song = song,
            generationId = 1L,
            urlResult = SongUrlResult.Success(audioReference, representationIdentity = representation),
            requestedLosslessQuality = false,
            device = DlnaDevice("uuid:input-test", "Renderer", "http://127.0.0.1/desc.xml", "127.0.0.1"),
            options = options,
            isCancelled = { false }
        )

    private fun track(cover: String?) = SongItem(1L, "Track", "Artist", "Album", 0L, 1_000L, cover)

    private fun LosslessSourceResolver.ResolutionOutcome.Ready.streamFile(): File =
        (streamContent as DlnaMediaServer.StreamContent.FileContent).file

    private fun audioFile(): File = temporaryFolder.newFile().apply { writeText("audio-source") }

    private fun stagingFiles(): List<File> = File(temporaryFolder.root, "dlna_staging").listFiles().orEmpty().toList()

    private fun httpClient(stream: InputStream, length: Long): OkHttpClient {
        val body = object : ResponseBody() {
            private val buffered = stream.source().buffer()
            override fun contentType() = "image/png".toMediaType()
            override fun contentLength(): Long = length
            override fun source(): BufferedSource = buffered
        }
        return OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
        }.build()
    }

    private class CountingInputStream(private val size: Int) : InputStream() {
        var bytesRead = 0
            private set
        var closed = false
            private set

        override fun read(): Int = if (bytesRead < size) { bytesRead++; 0 } else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesRead == size) return -1
            val count = minOf(length, size - bytesRead)
            buffer.fill(0, offset, offset + count)
            bytesRead += count
            return count
        }

        override fun close() { closed = true }
    }

    private companion object {
        const val COVER_LIMIT = 8 * 1024 * 1024
        const val HTTP_COVER = "https://covers.example.test/cover.png"
    }
}
