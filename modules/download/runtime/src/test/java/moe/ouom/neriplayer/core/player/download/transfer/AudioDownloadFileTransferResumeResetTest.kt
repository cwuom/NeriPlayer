package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceException
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceGuard
import moe.ouom.neriplayer.core.download.resource.failureKind
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.readWorkingResumeFingerprint
import moe.ouom.neriplayer.core.download.storage.working.ManagedDownloadWorkingStore
import moe.ouom.neriplayer.data.identity.stableKey
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDownloadFileTransferResumeResetTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a direct resume rejected with 416 discards the stale file and fingerprint`() {
        assertRejectedResumeIsDiscarded("https://example.test/song.m4a") { range ->
            assertEquals("bytes=1024-", range)
        }
    }

    @Test
    fun `a chunked resume rejected with 416 discards the stale file and fingerprint`() {
        assertRejectedResumeIsDiscarded(CURRENT_SOURCE_URL) { range ->
            val end = requireNotNull(Regex("bytes=1024-([0-9]+)").matchEntire(range)).groupValues[1]
            assertTrue(end.toLong() >= 1_024L)
        }
    }

    private fun assertRejectedResumeIsDiscarded(url: String, checkRange: (String) -> Unit) {
        val workingFile = File(tempFolder.newFolder(), "song.m4a.download")
        workingFile.writeBytes(ByteArray(1_024))
        assertTrue(
            AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
                destFile = workingFile,
                requestUrl = url,
                headers = mapOf("ETag" to listOf("\"previous\"")),
                expectedContentLength = 4_096L
            )
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            checkRange(requireNotNull(request.header("Range")))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(416).message("Range Not Satisfiable")
                .header("Content-Range", "bytes */512")
                .body(ByteArray(0).toResponseBody())
                .build()
        }.build()
        val transfer = AudioDownloadFileTransfer(RecordingTransferHooks(), 8_192L, 131_072L)

        assertThrows(DownloadRangeRestartRequiredException::class.java) {
            runBlocking {
                transfer.download(client, Request.Builder().url(url).build(), workingFile, "song.m4a", 1L, "song")
            }
        }
        assertFalse(workingFile.exists())
        assertNull(readWorkingResumeFingerprint(workingFile))
    }

    @Test
    fun `chunked restart after a source change reopens the operation staging directory`() = runBlocking {
        val operationDirectory = File(tempFolder.newFolder("download_staging"), "operation-a")
        operationDirectory.mkdirs()
        val workingFile = File(operationDirectory, "npdl_operation-a_song.m4a.download")
        workingFile.writeBytes(ByteArray(1_024) { 7 })
        val song = testSong(1L)
        assertTrue(ManagedDownloadWorkingStore.saveWorkingResumeMetadata(workingFile, song, "operation-a"))
        AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
            destFile = workingFile,
            requestUrl = PREVIOUS_SOURCE_URL,
            headers = mapOf("ETag" to listOf("\"previous\"")),
            expectedContentLength = 4_096L
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> partialContent(chain.request()) })
            .build()
        val transfer = AudioDownloadFileTransfer(
            hooks = RecordingTransferHooks(),
            readBufferBytes = 8_192L,
            preferredChunkSizeBytes = 1_048_576L
        )

        // 来源换成另一份表示时会丢弃旧字节，删除工作文件也会删掉空的 operation 目录
        val summary = transfer.download(
            client = client,
            request = Request.Builder().url(CURRENT_SOURCE_URL).build(),
            destFile = workingFile,
            displayFileName = "song.m4a",
            songId = 1L,
            songKey = "song-key",
            operationId = "operation-a"
        )

        assertEquals(BODY.size.toLong(), summary.actualBytes)
        assertArrayEquals(BODY, workingFile.readBytes())
        val pending = ManagedDownloadWorkingStore.listPendingResumableDownloadsInDirectory(
            requireNotNull(operationDirectory.parentFile)
        ).single()
        assertEquals(song.stableKey(), pending.song.stableKey())
        assertEquals("operation-a", pending.operationId)
        assertEquals("\"current\"", ManagedDownloadWorkingStore.readWorkingResumeFingerprint(workingFile)?.etag)
    }

    @Test
    fun `a full response replacing a range keeps the new prefix resumable after startup cleanup`() = runTest {
        val store = ManagedDownloadWorkingStore
        val song = testSong(1L)
        val file = store.createWorkingFile(tempFolder.root, song.stableKey(), "song.m4a", "old-folder")
        file.writeText("old")
        assertTrue(store.saveWorkingResumeMetadata(file, song, "current-op"))
        assertTrue(AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
            file, DIRECT_URL, mapOf("ETag" to listOf("\"old\""), "Last-Modified" to listOf("old-date")), 8L
        ))
        val prefix = ByteArray(MIB) { 5 }
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            if (requests.size == 1) response(request, prefix, MIB + 4L)
            else response(request, byteArrayOf(1, 2, 3, 4), start = MIB.toLong())
        }.build()
        val transfer = AudioDownloadFileTransfer(RecordingTransferHooks(), 65_536L, MIB.toLong())
        suspend fun download() = transfer.download(
            client, Request.Builder().url(DIRECT_URL).build(), file, "song.m4a", song.id, song.stableKey(),
            operationId = "current-op"
        )

        assertTrue(runCatching { download() }.exceptionOrNull() is IOException)
        assertEquals("bytes=3-", requests.single().header("Range"))
        assertEquals("\"old\"", requests.single().header("If-Range"))
        val staging = File(tempFolder.root, "download_staging")
        store.cleanupStagingFilesInDirectory(staging)
        val pending = store.listPendingResumableDownloadsInDirectory(staging).single()
        assertEquals(song.stableKey(), pending.song.stableKey())
        assertEquals("current-op", pending.operationId)
        assertEquals(file, pending.workingFile)
        assertArrayEquals(prefix, file.readBytes())
        assertNull(store.readWorkingResumeFingerprint(file)?.lastModified)
        download()
        assertEquals("bytes=$MIB-", requests.last().header("Range"))
        assertEquals("\"current\"", requests.last().header("If-Range"))
        assertArrayEquals(prefix + byteArrayOf(1, 2, 3, 4), file.readBytes())
    }

    @Test
    fun `one MiB fits with twenty MiB free for full and resumed responses`() = runTest {
        for (start in listOf(0L, 8L * MIB)) {
            val file = tempFolder.newFile("song-$start")
            RandomAccessFile(file, "rw").use { it.setLength(start) }
            if (start > 0L) {
                assertTrue(AudioDownloadTransferPolicy.updateWorkingResumeFingerprint(
                    file, DIRECT_URL, mapOf("ETag" to listOf("\"current\"")), start + MIB
                ))
            }
            val summary = downloadWithSpace(file, 20L * MIB, ByteArray(MIB), MIB.toLong(), start)
            assertEquals(start + MIB, summary.actualBytes)
            assertEquals(start + MIB, file.length())
        }
    }

    @Test
    fun `unknown and understated lengths still enforce the storage margin`() = runTest {
        val unknown = tempFolder.newFile("unknown")
        val error = runCatching { downloadWithSpace(unknown, 20L * MIB, BODY, -1L) }.exceptionOrNull()
        assertEquals(8L * MIB, (error as DownloadStorageSpaceException).requestedBytes)
        val large = tempFolder.newFile("large")
        val capped = runCatching { downloadWithSpace(large, 20L * MIB, BODY, 100L * MIB) }.exceptionOrNull()
        assertEquals(8L * MIB, (capped as DownloadStorageSpaceException).requestedBytes)
        val short = tempFolder.newFile("short")
        val growth = runCatching { downloadWithSpace(short, 20L * MIB, ByteArray(5 * MIB), 1L) }.exceptionOrNull()
        assertEquals(DownloadStorageSpaceFailureKind.CAPACITY_EXHAUSTED, (growth as DownloadStorageSpaceException).failureKind)
        assertTrue(short.length() in 1L..4L * MIB)
        val full = tempFolder.newFile("full")
        val exhausted = runCatching { downloadWithSpace(full, 16L * MIB, BODY, BODY.size.toLong()) }.exceptionOrNull()
        assertEquals(DownloadStorageSpaceFailureKind.CAPACITY_EXHAUSTED, (exhausted as DownloadStorageSpaceException).failureKind)
        assertEquals(0L, full.length())
    }

    private suspend fun downloadWithSpace(file: File, free: Long, body: ByteArray, length: Long, start: Long = 0L) =
        AudioDownloadFileTransfer(
            RecordingTransferHooks(), 65_536L, MIB.toLong(),
            spaceGuard = DownloadStorageSpaceGuard(usableSpaceOf = { free - (file.length() - start) })
        ).download(
            OkHttpClient.Builder().addInterceptor { response(it.request(), body, length, start) }.build(),
            Request.Builder().url(DIRECT_URL).build(), file, file.name, 1L, "key"
        )

    private fun response(request: Request, bytes: ByteArray, length: Long = bytes.size.toLong(), start: Long = 0L): Response {
        val body = object : ResponseBody() {
            private val buffer = Buffer().write(bytes)
            override fun contentType() = "audio/mp4".toMediaType()
            override fun contentLength() = length
            override fun source() = buffer
        }
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (start > 0L) 206 else 200).message("OK").header("ETag", "\"current\"").body(body)
        if (start > 0L) response.header("Content-Range", "bytes $start-${start + length - 1}/${start + length}")
        return response.build()
    }

    private fun partialContent(request: Request): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(206)
            .message("Partial Content")
            .header("Content-Range", "bytes 0-${BODY.size - 1}/${BODY.size}")
            .header("ETag", "\"current\"")
            .body(BODY.toResponseBody("audio/mp4".toMediaType()))
            .build()
    }

    private companion object {
        const val MIB = 1_048_576
        const val DIRECT_URL = "https://audio.example/song.m4a"
        val BODY = ByteArray(4_096) { index -> (index % 251).toByte() }
        const val PREVIOUS_SOURCE_URL =
            "https://rr1---sn-test.googlevideo.com/videoplayback?id=track&itag=140&source=youtube"
        const val CURRENT_SOURCE_URL =
            "https://rr1---sn-test.googlevideo.com/videoplayback?id=track&itag=251&source=youtube"
    }
}
