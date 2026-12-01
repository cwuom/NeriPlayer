@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import android.net.Uri
import android.os.SystemClock
import androidx.media3.datasource.DefaultDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayOrigin
import moe.ouom.neriplayer.core.player.lan.relay.LanCompleteAudioSnapshot
import moe.ouom.neriplayer.core.player.lan.media.LanCompleteAudioCache
import moe.ouom.neriplayer.core.player.lan.timing.LanRoomOutputTiming
import moe.ouom.neriplayer.data.model.lan.LanAction
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.lanltw.media.LanMediaDownload
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanPrerollPlaybackInstrumentedTest {
    @Test(timeout = 30_000L)
    fun theHostPlaysItsPublishedFileWithoutDownloadingAndRetainsItUntilPlaybackEnds() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("lan-host-direct-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val server = LanMediaServer()
        val cache = LanCompleteAudioCache()
        try {
            val snapshot = LanCompleteAudioSnapshot.create(context.cacheDir, file.length(), file::inputStream, {})
            val id = UUID.randomUUID().toString()
            val resource = LanStreamResource(id, "audio/flac", snapshot.byteLength, sha256 = snapshot.sha256)
            server.publishCompleteAudio(id, snapshot.file, "audio/flac")
            val cached = cache.obtain(resource, { server.borrowCompleteAudio(id) }) {
                error("the host must reuse its verified snapshot without an HTTP download")
            }
            assertEquals(snapshot.file, cached)
            server.stop()
            assertTrue("a local playback lease must survive resource retirement", cached.exists())
            withContext(Dispatchers.Main) {
                var ended = false
                val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, { ended = true }, {})
                try {
                    assertTrue(audio.prepareFile(id, cached, "audio/flac", 11_000))
                    val action = LanAction("PLAY", id, 11.0)
                    assertTrue(audio.diagnostics(), audio.arm(action, 0))
                    assertTrue(audio.diagnostics(), audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0))
                    withTimeout(8_000) { while (!ended) delay(20) }
                    assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                } finally { audio.release() }
            }
            cache.clear()
            assertFalse(cached.exists())
        } finally { server.stop(); cache.clear(); file.delete() }
    }

    @Test(timeout = 20_000L)
    fun theSameMediaIdCanReloadAReplacementCompleteFile() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val first = File.createTempFile("lan-original-", ".flac", context.cacheDir)
        val replacement = File.createTempFile("lan-replacement-", ".wav", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            first.outputStream().use { output -> input.copyTo(output) }
        }
        val dataBytes = 96_000
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(48_000).putInt(96_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(dataBytes).array()
        replacement.outputStream().use { output -> output.write(header); output.write(ByteArray(dataBytes)) }
        try {
            withContext(Dispatchers.Main) {
                val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, {})
                try {
                    val id = UUID.randomUUID().toString()
                    assertTrue(audio.prepareFile(id, first, "audio/flac", 0))
                    assertTrue(first.delete())
                    assertTrue(audio.prepareFile(id, replacement, "audio/wav", 0))
                    assertEquals(1_000L, audio.seekableDurationMs)
                } finally { audio.release() }
            }
        } finally { first.delete(); replacement.delete() }
    }

    @Test(timeout = 45_000L)
    fun completeFilesCanSeekNearTheEndAndFinishWithoutAMediaServer() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("lan-complete-play-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        var ended = false
        val server = LanMediaServer()
        val client = OkHttpClient()
        var downloaded: File? = null
        try {
            val snapshot = LanCompleteAudioSnapshot.create(context.cacheDir, file.length(), file::inputStream, {})
            val id = UUID.randomUUID().toString()
            server.publishCompleteAudio(id, snapshot.file, "audio/flac")
            server.start(30_000, true)
            val cached = LanMediaDownload(client).fetchResource("http://127.0.0.1".toHttpUrl(), server.listeningPort,
                server.grant("complete-file-test"), LanFileResource(id, snapshot.sha256, snapshot.byteLength, "audio/flac"),
                context.cacheDir, 1024L * 1024 * 1024)
            downloaded = cached
            server.stop()
            assertFalse(snapshot.file.exists())
            withContext(Dispatchers.Main) {
                val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, { ended = true }, {})
                try {
                    assertTrue(audio.prepareFile(id, cached, "audio/flac", 0))
                    assertTrue(audio.prepareFile(id, cached, "audio/flac", 11_000))
                    assertTrue(audio.seekable)
                    val action = LanAction("PLAY", id, 11.0)
                    assertTrue("complete file ARM failed: ${audio.diagnostics()}", audio.arm(action, 0))
                    assertTrue("complete file commit failed: ${audio.diagnostics()}",
                        audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0))
                    withTimeout(6_000) { while (!ended) delay(20) }
                    assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                } finally { audio.release() }
            }
        } finally {
            server.stop(); downloaded?.delete(); file.delete()
            client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test(timeout = 45_000L)
    fun repreparesCommittedFlacAtANonzeroPositionAfterChangingNudge() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val flac = File.createTempFile("lan-reprepare-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            flac.outputStream().use { output -> input.copyTo(output) }
        }
        val server = LanMediaServer()
        try {
            LanRelayOrigin.open(DefaultDataSource.Factory(context), Uri.fromFile(flac), "audio/flac").use { origin ->
                server.start(30_000, true)
                val id = UUID.randomUUID().toString()
                val token = server.grant("flac-reprepare-test")
                server.publishStream(id, origin.mime, origin.byteLength, origin.window::open)
                val url = "http://127.0.0.1:${server.listeningPort}/media/$id".toHttpUrl()
                withContext(Dispatchers.Main) {
                    val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, {})
                    try {
                        val prepared = audio.prepare(id, url, token, origin.mime, 0)
                        assertTrue("initial FLAC prepare failed: ${audio.diagnostics()}", prepared)
                        val firstAction = LanAction("PLAY", id, 0.0)
                        val firstArmed = audio.arm(firstAction, 0)
                        assertTrue("initial FLAC ARM failed: ${audio.diagnostics()}", firstArmed)
                        val firstCommitted = audio.commit(firstAction, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0)
                        assertTrue("initial FLAC commit failed: ${audio.diagnostics()}", firstCommitted)
                        withTimeout(3_000) { while (audio.positionSeconds < 1.137) delay(20) }

                        for (nudgeMs in listOf(20, 0)) {
                            val debounceMs = 150L
                            val resumeAtMs = (audio.positionSeconds * 1000).roundToLong() + debounceMs + 7
                            audio.cancelSchedule()
                            delay(debounceMs)
                            val reprepared = audio.prepare(id, url, token, origin.mime, resumeAtMs)
                            assertTrue("FLAC reprepare failed at $resumeAtMs nudge=$nudgeMs: ${audio.diagnostics()}", reprepared)
                            assertTrue("reprepared FLAC is not seekable at $resumeAtMs: ${audio.diagnostics()}", audio.seekable)
                            val nextAction = LanAction("PLAY", id, resumeAtMs / 1000.0)
                            val armed = audio.arm(nextAction, nudgeMs)
                            assertTrue("nonzero FLAC ARM failed at $resumeAtMs nudge=$nudgeMs: ${audio.diagnostics()}", armed)
                            assertFalse(audio.playing)
                            assertEquals("armed FLAC position differs at $resumeAtMs nudge=$nudgeMs: ${audio.diagnostics()}",
                                resumeAtMs / 1000.0, audio.positionSeconds, .02)
                            val committed = audio.commit(nextAction, SystemClock.elapsedRealtime() + 1_000.0, 0.0, nudgeMs)
                            assertTrue("nonzero FLAC commit failed at $resumeAtMs nudge=$nudgeMs: ${audio.diagnostics()}", committed)
                            withTimeout(3_000) { while (audio.positionSeconds < resumeAtMs / 1000.0 + .2) delay(20) }
                            assertTrue(audio.playing)
                            assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                        }
                    } finally {
                        audio.release()
                    }
                }
            }
        } finally {
            server.stop()
            flac.delete()
        }
    }

    @Test(timeout = 45_000L)
    fun holdsTheIntroAcrossColdOutputsAndCommitsWithoutRestarting() = runBlocking {
        exercise { audio, id, prepare ->
            repeat(2) {
                prepare()
                val action = LanAction("PLAY", id, 0.0)
                assertTrue("output did not warm: ${audio.diagnostics()}", audio.arm(action, 20))
                delay(400)
                assertEquals(0.0, audio.positionSeconds, .01)
                assertFalse(audio.playing)
                assertTrue(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())
                val deadline = SystemClock.elapsedRealtime() + 1_200L
                val commit = async(Dispatchers.Main.immediate) { audio.commit(action, deadline.toDouble(), 0.0, 20) }
                delay(100)
                assertFalse("music escaped before the frame deadline", audio.playing)
                assertTrue(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())
                val committed = withTimeout(3_000) { commit.await() }
                assertTrue("commit failed: ${audio.diagnostics()}", committed)
                withTimeout(2_000) { while (audio.positionSeconds < .1) delay(20) }
                assertTrue(audio.playing)
                assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                assertFalse(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())
                audio.cancelSchedule()
            }
        }
    }

    @Test(timeout = 30_000L)
    fun warmedOutputsCommitAtTheRoomSafetyDeadlineWithoutReleasingMusicEarly() = runBlocking {
        val failures = AtomicInteger()
        exercise(onError = { failures.incrementAndGet() }) { audio, id, prepare ->
            for (nudgeMs in listOf(0, 20)) {
                var phase = "prepare"
                try {
                    prepare()
                    val action = LanAction("PLAY", id, 0.0)
                    assertTrue(audio.diagnostics(), audio.arm(action, nudgeMs))
                    phase = "commit"
                    val deadline = SystemClock.elapsedRealtime() + maxOf(1_000L, 600L + nudgeMs)
                    val commit = async(Dispatchers.Main.immediate) {
                        audio.commit(action, deadline.toDouble(), 0.0, nudgeMs)
                    }
                    delay(100)
                    assertFalse("music escaped before the shared deadline", audio.playing)
                    assertTrue(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())
                    assertTrue(audio.diagnostics(), withTimeout(2_000) { commit.await() })
                    phase = "playing"
                    withTimeout(2_000) { while (audio.positionSeconds < .1) delay(20) }
                    assertTrue(audio.playing)
                    assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                    assertEquals(audio.diagnostics(), 0, failures.get())
                    audio.cancelSchedule()
                } catch (timeout: TimeoutCancellationException) {
                    throw AssertionError("phase=$phase nudge=$nudgeMs failures=${failures.get()} ${audio.diagnostics()}", timeout)
                }
            }
        }
    }

    @Test(timeout = 30_000L)
    fun lateAndCancelledCommitsKeepTheFirstMusicBufferHeld() = runBlocking {
        exercise { audio, id, prepare ->
            val action = LanAction("PLAY", id, 0.0)
            prepare()
            assertTrue("first output did not warm: ${audio.diagnostics()}", audio.arm(action, 0))
            assertFalse(audio.commit(action, SystemClock.elapsedRealtime() - 1.0, 0.0, 0))
            assertFalse(audio.playing)
            assertTrue(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())

            prepare()
            assertTrue("reprepared output did not warm: ${audio.diagnostics()}", audio.arm(action, 0))
            val deadline = SystemClock.elapsedRealtime() + 1_000
            val commit = async(Dispatchers.Main.immediate) { audio.commit(action, deadline.toDouble(), 0.0, 0) }
            delay(100)
            audio.cancelSchedule()
            assertFalse(withTimeout(2_000) { commit.await() })
            delay(1_000)
            assertFalse(audio.playing)
            assertEquals(0.0, audio.positionSeconds, .01)
            assertTrue(audio.diagnostics(), "musicBytes=0 " in audio.diagnostics())
        }
    }

    @Test(timeout = 20_000L)
    fun reportsOutputLossOnceAfterACommittedStart() = runBlocking {
        val failures = AtomicInteger()
        exercise(onError = { failures.incrementAndGet() }) { audio, id, prepare ->
            prepare()
            val action = LanAction("PLAY", id, 0.0)
            assertTrue(audio.arm(action, 0))
            val committed = audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0)
            assertTrue("commit failed before output-loss injection: ${audio.diagnostics()}", committed)
            withTimeout(2_000) { while (audio.positionSeconds < .1) delay(20) }
            val field = audio.javaClass.getDeclaredField("timing").apply { isAccessible = true }
            val timing = field.get(audio) as LanRoomOutputTiming
            timing.hardware.failPreroll(checkNotNull(timing.hardware.plan))

            withTimeout(2_000) { while (failures.get() == 0) delay(20) }
            assertEquals(1, failures.get())
            assertFalse(audio.playing)
            assertTrue(audio.diagnostics(), "playWhenReady=false " in audio.diagnostics())
            delay(500)
            assertEquals("the same output loss must be reported once", 1, failures.get())
        }
    }

    private suspend fun exercise(
        onError: () -> Unit = {},
        block: suspend (LanMedia3AudioEngine, String, suspend () -> Unit) -> Unit
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File.createTempFile("lan-preroll-", ".wav", context.cacheDir)
        val dataBytes = 48_000 * 2 * 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(dataBytes + 36).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(48_000).putInt(96_000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataBytes).array()
        wav.outputStream().use { output ->
            output.write(header)
            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            repeat(dataBytes / 2) { pcm.putShort(1234) }
            output.write(pcm.array())
        }
        val server = LanMediaServer()
        try {
            LanRelayOrigin.open(DefaultDataSource.Factory(context), Uri.fromFile(wav), "audio/wav").use { origin ->
                server.start(30_000, true)
                val id = UUID.randomUUID().toString()
                val token = server.grant("preroll-test")
                server.publishStream(id, origin.mime, origin.byteLength, origin.window::open)
                val url = "http://127.0.0.1:${server.listeningPort}/media/$id".toHttpUrl()
                withContext(Dispatchers.Main) {
                    val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, onError)
                    try {
                        block(audio, id) { assertTrue(audio.prepare(id, url, token, origin.mime, 0)) }
                    } finally {
                        audio.release()
                    }
                }
            }
        } finally {
            server.stop()
            wav.delete()
        }
    }
}
