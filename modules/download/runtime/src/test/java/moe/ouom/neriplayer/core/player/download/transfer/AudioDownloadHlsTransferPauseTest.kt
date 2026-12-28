package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.download.AudioDownloadManagerTransferPort
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDownloadHlsTransferPauseTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a pause after checking the HLS prefix prevents opening the working file`() {
        val file = File(tempFolder.root, "song.aac.download")
        val store = AudioHlsResumeStore()
        val recording = RecordingTransferHooks()
        val hooks = object : AudioDownloadHlsTransfer.Hooks by AudioDownloadManagerTransferPort {
            private var paused = false

            override fun sha256FilePrefixDigest(file: File, byteCount: Long): MessageDigest =
                store.sha256FilePrefixDigest(file, byteCount).also { paused = true }

            override fun <T> withWorkingFileMutation(
                songKey: String, stage: String, batchSessionId: Long?, attemptId: Long?,
                operationId: String?, block: () -> T
            ): T {
                if (paused) throw CancellationException()
                return block()
            }

            override fun ensureDownloadNotCancelled(
                songId: Long, songKey: String, destFile: File, batchSessionId: Long?,
                attemptId: Long?, operationId: String?
            ) {
                if (paused) throw CancellationException()
            }

            override fun resolveHlsResumeState(destFile: File, playlistFingerprint: String, operationId: String) =
                store.resolve(destFile, playlistFingerprint, operationId)

            override fun hasHlsResumeState(file: File?) = store.has(file)
            override fun newTrafficAccumulator() = recording.newTrafficAccumulator()
            override fun markTransferNetworkActivity(
                operationId: String?, attemptId: Long?, songKey: String, transferGeneration: Long?
            ) = Unit

            override fun <T> executeTrackedCall(
                client: OkHttpClient, request: Request, songKey: String, operationId: String?, block: (Response) -> T
            ): T = recording.executeTrackedCall(client, request, songKey, operationId, block)
        }
        val request = Request.Builder().url("https://example.test/song.m3u8").build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("#EXTM3U\nsegment.aac\n#EXT-X-ENDLIST".toResponseBody())
                .build()
        }.build()
        val transfer = AudioDownloadHlsTransfer(hooks, store, 1_024L, 1_024L, 512)

        assertThrows(CancellationException::class.java) {
            runBlocking { transfer.download(client, request, file, "song.aac", 1L, "song", 0L) }
        }
        assertFalse(file.exists())
    }
}
