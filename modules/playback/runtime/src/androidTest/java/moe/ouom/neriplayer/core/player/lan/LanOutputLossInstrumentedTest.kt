package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRouteOwner
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRoutePort
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRouteSnapshot
import moe.ouom.neriplayer.core.player.audio.route.PlayerManagerAudioDeviceRoutePort
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 两台手机在同一个真实房间里，其中一台拔掉耳机。模拟器没有耳机接口，所以只有系统的设备通知是模拟的 */
@RunWith(AndroidJUnit4::class)
class LanOutputLossInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Test(timeout = 120_000L)
    fun aMemberWhoLosesTheOutputGoesSilentAlone() = memberLosesEveryOutput(LanPermissions())

    @Test(timeout = 120_000L)
    fun aMemberWithoutPausePermissionGoesSilentAlone() = memberLosesEveryOutput(LanPermissions(playPause = false))

    @Test(timeout = 120_000L)
    fun aHostWhoLosesTheOutputPausesTheRoomUntilResumingByHand() = inRoom(LanPermissions(), hostIsUnderTest = true) { room ->
        for (output in outputs) {
            room.play()
            room.phone.unplug(output)
            assertFalse("${output.name}: ${room.diagnostics()}", room.hostPort.isPlaying())
            assertTrue(room.diagnostics(), room.host.state.value.audioSuspended)
            // 停止播放和房间状态是先后两条消息，两条都到了再检查
            withTimeoutOrNull(3_000) {
                while (room.memberPort.isPlaying() || room.member.state.value.room?.playback?.playing != false) delay(20)
            }
            delay(1_000)
            assertFalse("${output.name}: ${room.diagnostics()}", room.hostPort.isPlaying())
            assertFalse("${output.name}: ${room.diagnostics()}", room.memberPort.isPlaying())
            assertEquals(room.diagnostics(), false, room.member.state.value.room?.playback?.playing)
            assertFalse(room.diagnostics(), room.member.state.value.audioSuspended)

            assertTrue(LanPlaybackBinding.toggle())
            room.awaitBothPlaying("${output.name} resumed")
        }
    }

    private fun memberLosesEveryOutput(permissions: LanPermissions) = inRoom(permissions, hostIsUnderTest = false) { room ->
        for (output in outputs) {
            room.play()
            val revision = checkNotNull(room.host.state.value.room).playback.revision
            room.phone.unplug(output)
            assertFalse("${output.name}: ${room.diagnostics()}", room.memberPort.isPlaying())
            assertTrue(room.diagnostics(), room.member.state.value.audioSuspended)
            delay(1_000)
            assertFalse("${output.name}: ${room.diagnostics()}", room.memberPort.isPlaying())
            assertTrue(room.diagnostics(), room.hostPort.isPlaying())
            val playback = checkNotNull(room.host.state.value.room).playback
            assertTrue(room.diagnostics(), playback.playing)
            assertEquals(room.diagnostics(), revision, playback.revision)
            assertNull(room.diagnostics(), room.host.state.value.error)

            assertTrue(LanPlaybackBinding.toggle())
            room.awaitBothPlaying("${output.name} resumed")
            val apartMs = (room.hostPort.positionSeconds() - room.memberPort.positionSeconds()) * 1000
            assertEquals("${output.name}: ${room.diagnostics()}", 0.0, apartMs, 250.0)
        }
    }

    private inner class Room(http: OkHttpClient, file: File, permissions: LanPermissions, scope: CoroutineScope, hostIsUnderTest: Boolean) {
        val hostPort = LanEngineRoomPort(context, takesAudioFocus = false, file)
        val memberPort = LanEngineRoomPort(context, takesAudioFocus = false)
        val phone = Phone(scope, if (hostIsUnderTest) hostPort else memberPort, hostIsUnderTest)
        val host = LanSessionManager(context, http, if (hostIsUnderTest) phone else hostPort, { false }, {}, loadPermissions = { permissions })
        val member = LanSessionManager(context, http, if (hostIsUnderTest) memberPort else phone, { false }, {})

        fun diagnostics() = "host=${host.state.value.error}/${host.state.value.room?.playback} ${hostPort.audioDiagnostics()} " +
            "member=${member.state.value.error}/${member.state.value.room?.playback} ${memberPort.audioDiagnostics()}"

        suspend fun open() {
            host.host("Host")
            val open = withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            member.join("127.0.0.1:${open.port}", checkNotNull(open.room).id, "Member")
            withTimeout(15_000) { member.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
        }

        /** 每轮都从头放，测试歌曲只有十四秒 */
        suspend fun play() {
            if (host.state.value.room?.playback?.playing == true) {
                host.requestPlayback("SEEK", hostPort.currentTrack(), 0.0)
                withTimeoutOrNull(5_000) { while (hostPort.isPlaying()) delay(10) }
            } else host.requestPlayback("PLAY_PAUSE", hostPort.currentTrack(), 0.0)
            awaitBothPlaying("start")
        }

        suspend fun awaitBothPlaying(stage: String) {
            waitForBoth()
            // 模拟器的输出偶尔在起播前断流，房间按设计拒绝这次起播；只有这个原因才像用户那样再按一次播放
            var presses = 0
            while (!bothPlay() && refusedByUnderrun() && presses++ < 3) {
                host.requestPlayback("PLAY_PAUSE", hostPort.currentTrack(), hostPort.positionSeconds())
                waitForBoth()
            }
            delay(500)
            assertTrue("$stage: ${diagnostics()}", bothPlay())
            assertFalse("$stage: ${diagnostics()}", anySuspended())
        }

        private suspend fun waitForBoth() = withTimeoutOrNull(12_000) { while (!bothPlay()) delay(20) }
        private fun bothPlay() = hostPort.isPlaying() && memberPort.isPlaying()
        private fun anySuspended() = host.state.value.audioSuspended || member.state.value.audioSuspended
        private fun refusedByUnderrun() =
            !anySuspended() && host.state.value.error == "LOAD_TIMEOUT" && "prerollFailure=audio-underrun" in diagnostics()

        suspend fun close() {
            withContext(Dispatchers.Main) { member.leave(); host.leave() }
            withTimeout(10_000) { member.state.first { !it.active }; host.state.first { !it.active } }
        }
    }

    /** 被测的手机：播放引擎和设备通知的处理都是正式代码，与房间的接法和 LanPlayerAdapter 相同 */
    private class Phone(scope: CoroutineScope, private val audio: LanEngineRoomPort, private val isHost: Boolean) :
        LanPlaybackPort by audio, LanScheduledAudioPort by audio {
        private var failed: (String) -> Unit = {}
        private var output = speaker
        private val route = AudioDeviceRouteOwner(scope, object : AudioDeviceRoutePort by PlayerManagerAudioDeviceRoutePort {
            override fun snapshot(): AudioDeviceRouteSnapshot =
                PlayerManagerAudioDeviceRoutePort.snapshot().copy(isPlaying = audio.isPlaying(), playWhenReady = audio.isPlaying())
            override fun readCurrentDevice(refreshConnections: Boolean, previous: AudioDevice?): AudioDevice = output
            override fun publishCurrentDevice(device: AudioDevice) = Unit
            override fun registerCallback(callback: AudioDeviceCallback) = Unit
            override fun unregisterCallback(callback: AudioDeviceCallback) = Unit
            override fun logSnapshot(reason: String) = Unit
        })

        fun unplug(device: AudioDevice) {
            output = device
            route.onDeviceChange(usbTopologyChanged = false)
            output = speaker
            route.onDeviceChange(usbTopologyChanged = false) { it == device }
        }

        override fun watchAudioFailure(handler: (String) -> Unit) {
            failed = handler
            audio.watchAudioFailure(handler)
        }

        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) {
            audio.begin(onCommand, onStop)
            LanPlaybackBinding.externalAudio = true
            LanPlaybackBinding.interruptAudio = { failed(it) }
            LanPlaybackBinding.isHost = { isHost }
            LanPlaybackBinding.command = onCommand
        }

        override fun end() {
            LanPlaybackBinding.clear()
            audio.end()
        }
    }

    private fun inRoom(permissions: LanPermissions, hostIsUnderTest: Boolean, block: suspend (Room) -> Unit): Unit = runBlocking {
        val file = File.createTempFile("lan-output-loss-", ".flac", context.cacheDir)
        val http = OkHttpClient()
        try {
            instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            withContext(Dispatchers.Main) {
                val room = Room(http, file, permissions, this, hostIsUnderTest)
                try {
                    room.open()
                    block(room)
                } finally {
                    // 整体超时会取消协程，不退出房间会影响后面的测试
                    withContext(NonCancellable) { room.close() }
                }
            }
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
            file.delete()
        }
    }

    private companion object {
        val outputs = listOf(
            AudioDevice("wired headphones", AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 1),
            AudioDevice("Bluetooth headset", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 2),
            AudioDevice("USB DAC", AudioDeviceInfo.TYPE_USB_HEADSET, 3),
        )
        val speaker = AudioDevice("speaker", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
