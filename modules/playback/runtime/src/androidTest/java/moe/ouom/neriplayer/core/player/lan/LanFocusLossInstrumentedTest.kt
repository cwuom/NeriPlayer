package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanAction
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanFocusLossInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var originalFocusMode = ""

    /** Android 15 起系统拒绝不在前台的应用取得音频焦点，而这里的测试没有界面 */
    @Before fun allowAudioFocus() {
        val current = shell("appops get ${context.packageName} TAKE_AUDIO_FOCUS")
        val mode = Regex("(?m)^(?:TAKE_AUDIO_FOCUS|Default mode): (\\w+)").find(current)
        originalFocusMode = checkNotNull(mode) { "unknown focus mode: $current" }.groupValues[1]
        setAudioFocusMode("allow")
    }

    @After fun restoreAudioFocus() = setAudioFocusMode(originalFocusMode)

    @Test(timeout = 30_000L)
    fun aPhoneCallWhileTheMainThreadIsBusyIsReportedAsAnInterruption() =
        focusLossIsReportedAsAnInterruption(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)

    @Test(timeout = 30_000L)
    fun anotherPlayerWhileTheMainThreadIsBusyIsReportedAsAnInterruption() =
        focusLossIsReportedAsAnInterruption(AudioManager.AUDIOFOCUS_GAIN)

    @Test(timeout = 30_000L)
    fun aPhoneCallWhileTheCompensationIsBeingChangedIsReportedAsAnInterruption() =
        focusLossIsReportedAsAnInterruption(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) { audio ->
            assertTrue(audio.diagnostics(), audio.liveNudgeSupported)
            audio.changeNudge(40)
            assertTrue("the change was not taken up: ${audio.diagnostics()}", audio.liveNudgeSupported)
        }

    @Test(timeout = 30_000L)
    fun aStartWithoutTheFocusAfterALossIsReportedAgain() =
        focusLossIsReportedAsAnInterruption(AudioManager.AUDIOFOCUS_GAIN, after = { audio, reports ->
            withContext(Dispatchers.IO) { setAudioFocusMode("ignore") }
            assertFalse(audio.diagnostics(), audio.arm(LanAction("PLAY", checkNotNull(audio.mediaId), 2.0), 0))
            delay(700)
            assertEquals(audio.diagnostics(), listOf("interrupted", "interrupted"), reports)
        })

    private fun focusLossIsReportedAsAnInterruption(
        gain: Int,
        after: suspend (LanMedia3AudioEngine, List<String>) -> Unit = { _, _ -> },
        before: (LanMedia3AudioEngine) -> Unit = {},
    ) = withSong { file ->
        withContext(Dispatchers.Main) {
            val reports = mutableListOf<String>()
            val audio = LanMedia3AudioEngine(context, true, { _, _, _ -> }, {}, { reports += "ended" }, { reports += "error" },
                { reports += "interrupted" })
            try {
                val id = UUID.randomUUID().toString()
                assertTrue(audio.prepareFile(id, file, "audio/flac", 2_000))
                val action = LanAction("PLAY", id, 2.0)
                var started = false
                repeat(START_ATTEMPTS) {
                    started = started || audio.arm(action, 0) &&
                        audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0)
                }
                assertTrue("start: ${audio.diagnostics()}", started)
                withTimeoutOrNull(3_000) { while (reports.isEmpty() && audio.positionSeconds < 2.5) delay(20) }
                assertTrue("before the call: $reports ${audio.diagnostics()}", audio.playing && reports.isEmpty())

                before(audio)
                loseAudioFocusWhileTheMainThreadIsBusy(gain, audio::diagnostics) {
                    withTimeoutOrNull(3_000) { while (reports.isEmpty()) delay(20) }
                    delay(700)
                    assertEquals(audio.diagnostics(), listOf("interrupted"), reports)
                }
                assertFalse(audio.playing)
                after(audio, reports)
            } finally { audio.release() }
        }
    }

    @Test(timeout = 60_000L)
    fun aMembersPhoneCallDoesNotStopTheRoom() = focusLossDoesNotStopTheRoom(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)

    @Test(timeout = 60_000L)
    fun anotherPlayerOnAMembersPhoneDoesNotStopTheRoom() = focusLossDoesNotStopTheRoom(AudioManager.AUDIOFOCUS_GAIN)

    private fun focusLossDoesNotStopTheRoom(gain: Int) = withSong { file ->
        val http = OkHttpClient()
        val hostPort = LanEngineRoomPort(context, takesAudioFocus = false, file)
        val memberPort = LanEngineRoomPort(context, takesAudioFocus = true)
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val member = LanSessionManager(context, http, memberPort, { false }, {})
        fun diagnostics() = "host=${host.state.value.error}/${host.state.value.room?.playback} ${hostPort.audioDiagnostics()} " +
            "member=${member.state.value.error}/${member.state.value.room?.playback} ${memberPort.audioDiagnostics()}"
        suspend fun playsTogether(started: () -> Boolean = { true }, start: () -> Unit): Boolean {
            start()
            repeat(START_ATTEMPTS) { attempt ->
                if (attempt > 0) {
                    delay(1_000)
                    host.requestPlayback("PLAY_PAUSE", hostPort.currentTrack(), hostPort.positionSeconds())
                }
                withTimeoutOrNull(10_000) {
                    while (host.state.value.error == null && !(hostPort.isPlaying() && memberPort.isPlaying() && started())) delay(20)
                }
                if (host.state.value.error != "LOAD_TIMEOUT") return hostPort.isPlaying() && memberPort.isPlaying()
            }
            return false
        }
        try {
            withContext(Dispatchers.Main) {
                host.host("Host")
                val open = withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
                member.join("127.0.0.1:${open.port}", checkNotNull(open.room).id, "Member")
                withTimeout(15_000) { member.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
                val started = playsTogether({ hostPort.positionSeconds() >= 1 && memberPort.positionSeconds() >= 1 }) {
                    host.requestPlayback("PLAY_PAUSE", hostPort.currentTrack(), 0.0)
                }
                assertTrue("the room did not start: ${diagnostics()}", started)
                val revision = checkNotNull(host.state.value.room).playback.revision

                loseAudioFocusWhileTheMainThreadIsBusy(gain, memberPort::audioDiagnostics) {
                    withTimeoutOrNull(3_000) { while (memberPort.reports.isEmpty()) delay(20) }
                    delay(1_500)
                    assertEquals(diagnostics(), listOf("AUDIO_SUSPENDED"), memberPort.reports)
                    assertTrue(diagnostics(), member.state.value.audioSuspended)
                    assertFalse(diagnostics(), memberPort.isPlaying())
                    assertTrue(diagnostics(), hostPort.isPlaying())
                    assertNull(diagnostics(), host.state.value.error)
                    val playback = checkNotNull(host.state.value.room).playback
                    assertTrue(diagnostics(), playback.playing)
                    assertEquals(diagnostics(), revision, playback.revision)
                }

                val resumed = playsTogether { member.sync() }
                assertTrue("the room did not play together again: ${diagnostics()}", resumed)
                assertFalse(diagnostics(), member.state.value.audioSuspended)
            }
        } finally {
            withContext(Dispatchers.Main) { member.leave(); host.leave() }
            withTimeout(10_000) { member.state.first { !it.active }; host.state.first { !it.active } }
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    /** 主线程一直卡到输出已被暂停，每 200 毫秒一次的输出检查因此排在“失去焦点”的通知前面 */
    private suspend fun loseAudioFocusWhileTheMainThreadIsBusy(gain: Int, diagnostics: () -> String, check: suspend () -> Unit) {
        val manager = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(gain).setOnAudioFocusChangeListener { }.build()
        try {
            SystemClock.sleep(300)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(request))
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while ("prerollFailure=audio-output-paused" !in diagnostics() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(5)
            assertTrue("the output was not paused: ${diagnostics()}", "prerollFailure=audio-output-paused" in diagnostics())
            check()
        } finally {
            manager.abandonAudioFocusRequest(request)
        }
    }

    private fun setAudioFocusMode(mode: String) {
        shell("appops set ${context.packageName} TAKE_AUDIO_FOCUS $mode")
    }

    private fun shell(command: String): String {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
    }

    private fun withSong(block: suspend (File) -> Unit): Unit = runBlocking {
        val file = File.createTempFile("lan-focus-loss-", ".flac", context.cacheDir)
        try {
            instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            block(file)
        } finally { file.delete() }
    }

    private companion object {
        /** 模拟器很忙时输出会在起播瞬间断流，这次起播作废，和用户一样再按一次播放 */
        const val START_ATTEMPTS = 3
    }
}
