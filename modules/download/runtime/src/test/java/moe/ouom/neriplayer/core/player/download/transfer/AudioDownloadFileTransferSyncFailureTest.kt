package moe.ouom.neriplayer.core.player.download.transfer

import java.io.FileOutputStream
import java.io.SyncFailedException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDownloadFileTransferSyncFailureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a direct download fails when the final sync fails`() {
        assertSyncFailure("https://example.test/song.m4a") { true }
    }

    @Test
    fun `a failed chunk sync leaves the durable prefix unchanged`() {
        val progress = assertSyncFailure(CHUNKED_URL) { it.durableBytesRead == 0L }

        assertEquals(0L, progress.last().durableBytesRead)
    }

    @Test
    fun `a chunked download still requires a final sync after publishing the last checkpoint`() {
        assertSyncFailure(CHUNKED_URL) { it.durableBytesRead == it.totalBytes }
    }

    private fun assertSyncFailure(
        url: String,
        closeAfter: (DownloadProgress) -> Boolean
    ): List<DownloadProgress> {
        val file = tempFolder.newFile("song.m4a.download")
        val recording = RecordingTransferHooks()
        val hooks = object : AudioDownloadFileTransfer.Hooks by recording {
            private lateinit var output: FileOutputStream

            override fun <T> withWorkingFileMutation(
                songKey: String, stage: String, batchSessionId: Long?, attemptId: Long?,
                operationId: String?, block: () -> T
            ): T = block().also { if (it is FileOutputStream) output = it }

            override fun publishProgress(progress: DownloadProgress) {
                recording.publishProgress(progress)
                // 整段已写入，关闭描述符只让接下来的刷盘失败
                if (closeAfter(progress)) {
                    assertEquals(progress.totalBytes, file.length())
                    output.close()
                }
            }
        }
        val body = ByteArray(8_192)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("Partial Content")
                .header("Content-Range", "bytes 0-${body.lastIndex}/${body.size}")
                .body(body.toResponseBody())
                .build()
        }.build()
        val transfer = AudioDownloadFileTransfer(hooks, body.size.toLong(), 1_048_576L)
        assertThrows(SyncFailedException::class.java) {
            runBlocking {
                transfer.download(client, Request.Builder().url(url).build(), file, "song.m4a", 1L, "song")
            }
        }
        return recording.progress
    }

    private companion object {
        const val CHUNKED_URL = "https://rr1---sn-test.googlevideo.com/videoplayback?id=track&source=youtube"
    }
}
