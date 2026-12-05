package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDownloadFileTransferResumeResetTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `chunked restart after a source change reopens the operation staging directory`() = runBlocking {
        val operationDirectory = File(tempFolder.newFolder("download_staging"), "operation-a")
        operationDirectory.mkdirs()
        val workingFile = File(operationDirectory, "npdl_operation-a_song.m4a.download")
        workingFile.writeBytes(ByteArray(1_024) { 7 })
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
            hooks = DirectHooks(),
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

    private class DirectHooks : AudioDownloadFileTransfer.Hooks {
        override fun ensureDownloadNotCancelled(
            songId: Long,
            songKey: String,
            destFile: File,
            batchSessionId: Long?,
            attemptId: Long?,
            operationId: String?
        ) = Unit

        override fun <T> withWorkingFileMutation(
            songKey: String,
            stage: String,
            batchSessionId: Long?,
            attemptId: Long?,
            operationId: String?,
            block: () -> T
        ): T = block()

        override fun deleteWorkingFile(file: File?) {
            deleteWorkingDownloadArtifacts(file)
        }

        override fun storageSpaceOwnerKey(
            operationId: String?,
            attemptId: Long?,
            songKey: String,
            file: File
        ): String = "transfer-test:${file.absolutePath}"

        override fun <T> executeTrackedCall(
            client: OkHttpClient,
            request: Request,
            songKey: String,
            operationId: String?,
            block: (Response) -> T
        ): T = client.newCall(request).execute().use(block)

        override fun newTrafficAccumulator(): TrafficByteAccumulator =
            TrafficByteAccumulator(Long.MAX_VALUE) {}

        override fun markTransferNetworkActivity(
            operationId: String?,
            attemptId: Long?,
            songKey: String,
            transferGeneration: Long?
        ) = Unit

        override fun publishProgress(progress: DownloadProgress) = Unit

        override fun resolveVisibleDownloadFileName(
            requestedName: String,
            actualName: String
        ): String = requestedName
    }

    private companion object {
        val BODY = ByteArray(4_096) { index -> (index % 251).toByte() }
        const val PREVIOUS_SOURCE_URL =
            "https://rr1---sn-test.googlevideo.com/videoplayback?id=track&itag=140&source=youtube"
        const val CURRENT_SOURCE_URL =
            "https://rr1---sn-test.googlevideo.com/videoplayback?id=track&itag=251&source=youtube"
    }
}
