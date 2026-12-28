package moe.ouom.neriplayer.core.player.download.runtime

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Base64
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongSourceTags
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AudioDownloadPostCoreSidecarsTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a completed song can save lyrics and cover without an active transfer`() = runBlocking {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg=="
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val song = testSong(93_143L).copy(
            album = SongSourceTags.BILIBILI,
            matchedLyric = "[00:01.00]first line",
            coverUrl = "http://127.0.0.1:${server.address.port}/cover.png"
        )
        try {
            server.createContext("/cover.png") { exchange ->
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.sendResponseHeaders(200, png.size.toLong())
                exchange.responseBody.use { it.write(png) }
            }
            server.start()
            withDefaultDownloadRoot(directory) { context, root ->
                val audio = File(root, "finished.mp3").apply { writeText("audio") }
                val sidecars = AudioDownloadManager.sidecars.downloadSidecarsForCompletedAudio(
                    context, song, ManagedDownloadStoredEntryMapper.fromFile(audio), "enrich"
                )

                assertEquals(song.matchedLyric, File(checkNotNull(sidecars.lyricReference)).readText())
                assertArrayEquals(png, File(checkNotNull(sidecars.coverReference)).readBytes())
            }
        } finally {
            server.stop(0)
            AudioDownloadManager.completedAudioReferenceRegistry.clearPartialSidecarReferences(song.stableKey())
        }
    }

    @Test
    fun `an earlier batch cancellation does not mask a cover request IO failure`() {
        val cancellation = AudioDownloadCancellation(
            AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership()),
            AudioDownloadProgressStore(2),
            AudioHlsResumeStore()
        )
        cancellation.cancelDownload()
        val failure = IOException("connection lost")
        val client = OkHttpClient.Builder().addInterceptor { throw failure }.build()
        val request = Request.Builder().url("https://example.invalid/cover").build()

        val error = assertThrows(IOException::class.java) {
            cancellation.executeTrackedCall(client, request, "song", "enrich", requireActiveAttempt = false) {
                error("unexpected response")
            }
        }
        assertSame(failure, error)
    }
}
