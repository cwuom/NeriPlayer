package moe.ouom.neriplayer.core.player.audio.route

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 房间的声音由另一个播放引擎发出，拔掉耳机时要停的是它，普通播放器不能被静音 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanRoomOutputLossTest {
    private val manager = PlayerManager
    private val previousMainScope = manager.mainScope
    private val fake = FakeExoPlayer()
    private val interruptions = mutableListOf<String>()
    private val commands = mutableListOf<String>()

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        fake.volume = 0.8f
    }

    @After
    fun tearDown() {
        LanPlaybackBinding.clear()
        manager.playbackVolume.overrideAudioRouteMuteForTest(null, requiresExplicitRestore = false, suppressed = false)
        roomPlays(false)
        manager.runtimeSession.installForTest(mainScope = previousMainScope)
        manager.engine.installForTest(initializationInProgress = false)
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `a member who unplugs wired headphones stops only the room sound of this phone`() = memberLoses(wired)

    @Test
    fun `a member whose Bluetooth headset disconnects stops only the room sound of this phone`() = memberLoses(bluetooth)

    @Test
    fun `a member who unplugs a USB DAC stops only the room sound of this phone`() = memberLoses(usb)

    @Test
    fun `a host who unplugs wired headphones pauses the room and stays silent until resuming by hand`() = hostLoses(wired)

    @Test
    fun `a host who unplugs a USB DAC pauses the room and stays silent until resuming by hand`() = hostLoses(usb)

    @Test
    fun `a host whose Bluetooth headset disconnects pauses the room and stays silent until resuming by hand`() = hostLoses(bluetooth)

    @Test
    fun `a Bluetooth headset that comes back does not start the room of a host again`() = inRoom(host = true, bluetooth) { phone ->
        phone.owner.register()
        phone.unplug()
        roomPlays(false)
        advanceTimeBy(200L)
        phone.plug(bluetooth)
        advanceTimeBy(2_000L)
        assertEquals(listOf("AUDIO_SUSPENDED"), interruptions)
        assertTrue("the room must wait for the user: $commands", commands.isEmpty())
        assertUntouchedPlayer()
    }

    @Test
    fun `the late device notice after the noisy broadcast leaves the normal player alone`() = inRoom(host = false) { phone ->
        phone.owner.register()
        assertTrue(manager.handleAudioBecomingNoisy())
        roomPlays(false)
        phone.unplug()
        assertUntouchedPlayer()
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `outside a LAN room the normal player is still muted and paused`() = outsideRoom(wired) { phone ->
        phone.unplug()
        assertEquals(0f, fake.volume, 0f)
        assertTrue(manager.audioRouteMuteSuppressedFlow.value)
        advanceTimeBy(2_000L)
        assertFalse("the normal player was not paused", manager.playWhenReadyFlow.value || manager.isPlayingFlow.value)
        assertTrue("no room was told: $interruptions $commands", interruptions.isEmpty() && commands.isEmpty())
    }

    @Test
    fun `a playlist the big screen is still loading does not start on the speaker after unplugging`() {
        for (output in listOf(wired, bluetooth)) outsideRoom(output) { phone ->
            val chosen = manager.localControlVersion.value
            phone.unplug()
            advanceTimeBy(2_000L)
            assertNotEquals("the waiting request of ${output.name} was kept", chosen, manager.localControlVersion.value)
        }
    }

    @Test
    fun `a playlist chosen while nothing plays does not start on the speaker after unplugging either`() {
        for (output in listOf(wired, usb, bluetooth)) outsideRoom(output, playing = false) { phone ->
            val chosen = manager.localControlVersion.value
            phone.unplug()
            advanceTimeBy(2_000L)
            assertNotEquals("the waiting request of ${output.name} was kept", chosen, manager.localControlVersion.value)
            assertFalse("a paused player needs no muting", manager.audioRouteMuteSuppressedFlow.value)
            assertEquals(0.8f, fake.volume, 0f)
        }
    }

    @Test
    fun `plugging headphones in keeps the playlist the big screen is loading`() = outsideRoom(speaker, playing = false) { phone ->
        val chosen = manager.localControlVersion.value
        phone.plug(wired)
        phone.plug(bluetooth)
        assertEquals(chosen, manager.localControlVersion.value)
    }

    @Test
    fun `a host who unplugs headphones does not start the playlist that is still loading`() = inRoom(host = true) { phone ->
        phone.owner.register()
        val chosen = manager.localControlVersion.value
        phone.unplug()
        assertNotEquals(chosen, manager.localControlVersion.value)
    }

    @Test
    fun `a Bluetooth headset that only flickers keeps the playlist the big screen is loading`() = outsideRoom(bluetooth) { phone ->
        val chosen = manager.localControlVersion.value
        phone.unplug()
        advanceTimeBy(200L)
        phone.plug(bluetooth)
        advanceTimeBy(2_000L)
        assertEquals(chosen, manager.localControlVersion.value)
        assertTrue("the music went on", manager.playWhenReadyFlow.value && manager.isPlayingFlow.value)
    }

    private fun memberLoses(output: AudioDevice) = inRoom(host = false, output) { phone ->
        phone.owner.register()
        phone.unplug()
        assertEquals("the room sound was not stopped at once", listOf("AUDIO_SUSPENDED"), interruptions)
        roomPlays(false)
        advanceTimeBy(2_000L)
        assertUntouchedPlayer()
        assertTrue("a member must not command the room: $commands", commands.isEmpty())
    }

    private fun hostLoses(output: AudioDevice) = inRoom(host = true, output) { phone ->
        phone.owner.register()
        phone.unplug()
        assertEquals("the room was not paused at once", "AUDIO_SUSPENDED", interruptions.firstOrNull())
        roomPlays(false)
        advanceTimeBy(2_000L)
        assertUntouchedPlayer()
        assertTrue("the room pauses through the interruption: $commands", commands.isEmpty())
    }

    private fun assertUntouchedPlayer() {
        assertFalse("the normal player was muted", manager.audioRouteMuteSuppressedFlow.value)
        assertEquals(0.8f, fake.volume, 0f)
    }

    private fun inRoom(host: Boolean, output: AudioDevice = wired, block: TestScope.(Phone) -> Unit) = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        LanPlaybackBinding.externalAudio = true
        LanPlaybackBinding.isHost = { host }
        LanPlaybackBinding.command = { intent, _, _ -> commands += intent }
        LanPlaybackBinding.interruptAudio = { interruptions += it }
        roomPlays(true)
        fake.installInto(manager) { block(Phone(backgroundScope, output)) }
    }

    private fun outsideRoom(output: AudioDevice, playing: Boolean = true, block: TestScope.(Phone) -> Unit) = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        // 暂停时会顺手启动真正的播放器，这里只看路由变化后的处理
        manager.engine.installForTest(initializationInProgress = true)
        fake.playWhenReady = playing
        if (!playing) manager.playbackResume.updateResumeRequested(false)
        roomPlays(playing)
        fake.installInto(manager) {
            val phone = Phone(backgroundScope, output)
            phone.owner.register()
            block(phone)
        }
    }

    private fun roomPlays(playing: Boolean) {
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, playing)
        manager.nowPlaying.publishPlayWhenReady(playing)
    }

    /** 只替换系统给出的设备，其余都走播放器真正的接线 */
    private class Phone(scope: CoroutineScope, private var output: AudioDevice) {
        val owner = AudioDeviceRouteOwner(scope, object : AudioDeviceRoutePort by PlayerManagerAudioDeviceRoutePort {
            override fun readCurrentDevice(refreshConnections: Boolean, previous: AudioDevice?): AudioDevice = output
            override fun publishCurrentDevice(device: AudioDevice) = Unit
            override fun registerCallback(callback: AudioDeviceCallback) = Unit
            override fun unregisterCallback(callback: AudioDeviceCallback) = Unit
            override fun logSnapshot(reason: String) = Unit
        }) { 0L }

        fun unplug() {
            val removed = output
            output = speaker
            owner.onDeviceChange(usbTopologyChanged = removed.type == usb.type) { it == removed }
        }

        fun plug(device: AudioDevice) {
            output = device
            owner.onDeviceChange(usbTopologyChanged = false)
        }
    }

    private companion object {
        val wired = AudioDevice("wired", AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 1)
        val bluetooth = AudioDevice("headset", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 2)
        val usb = AudioDevice("DAC", AudioDeviceInfo.TYPE_USB_HEADSET, 3)
        val speaker = AudioDevice("speaker", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
