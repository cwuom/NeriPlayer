package moe.ouom.neriplayer.core.mod.signal

import android.content.Intent
import android.media.AudioDeviceInfo
import android.net.NetworkCapabilities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModSignal
import moe.ouom.neriplayer.mod.hook.ModTimer
import moe.ouom.neriplayer.mod.manifest.ModQualityLevel
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSignalsTest {
    private val song = SongItem(1L, "Song", "Artist", "Album", 1L, 200_000L, null)

    @Test
    fun theCurrentStateComesFirstAndOnlyWhileSomebodyListens() = runTest {
        val listeners = MutableStateFlow(emptyList<Any>())
        val state = MutableStateFlow(1)
        val ready = CompletableDeferred<Unit>()
        val told = mutableListOf<Int>()
        var started = 0
        val job = launch { statesFor(listeners, ready::await) { state.onStart { started++ } }.collect(told::add) }

        runCurrent()
        assertEquals("nobody listens", 0, started)
        listeners.value = listOf("a")
        runCurrent()
        assertEquals("the app is not in use", 0, started)
        ready.complete(Unit)
        runCurrent()
        state.value = 2
        runCurrent()
        assertEquals(listOf(1, 2), told)
        listeners.value = listOf("a", "b")
        runCurrent()
        assertEquals("a new mod learns the current state", listOf(1, 2, 2), told)
        assertEquals(1, state.subscriptionCount.value)
        listeners.value = emptyList()
        runCurrent()
        assertEquals(0, state.subscriptionCount.value)
        job.cancel()
    }

    @Test
    fun onlySeeksMadeHereCount() {
        fun seek(type: String = "SEEK", source: PlaybackCommandSource = PlaybackCommandSource.LOCAL, positionMs: Long? = 5L) =
            PlaybackCommand(type, source, positionMs = positionMs)
        assertEquals(ModSignal.Seeked(song, 5L), seekOf(seek(), song))
        assertNull(seekOf(seek(type = "PLAY"), song))
        assertNull(seekOf(seek(source = PlaybackCommandSource.REMOTE_SYNC), song))
        assertNull(seekOf(seek(positionMs = null), song))
        assertNull(seekOf(seek(), null))
    }

    @Test
    fun theQualityIsToldInTheWordsOfMods() {
        val info = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "jymaster", codecLabel = "FLAC", bitrateKbps = 900, sampleRateHz = 96_000, bitDepth = 24)
        val told = qualityOf(song, info)
        assertEquals(ModSignal.Quality(song, ModQuality.HiRes, "FLAC", 900, 96_000, 24), told)
        assertEquals(ModQuality.Standard, qualityOf(song, info.copy(source = PlaybackAudioSource.BILIBILI, qualityKey = "low")).quality)
        assertNull(qualityOf(song, info.copy(qualityKey = null)).quality)
        assertNull("a file has no levels", qualityOf(song, info.copy(source = PlaybackAudioSource.LOCAL)).quality)
    }

    @Test
    fun ownLevelsOfAModAreToldWithTheirNearestCommonOne() {
        val source = ModSourceSpec("Demo", listOf("exhigh", "master"), levels = listOf(ModQualityLevel("master", "Master", like = "hires")))
        val master = ModLevels.of(source).find("master")
        val limit = PlaybackLimit(PlaybackLimit.Kind.Preview, message = "60 s")
        val info = PlaybackAudioInfo(PlaybackAudioSource.MOD, qualityKey = "mod:master", codecLabel = "FLAC", limit = limit)
        val told = qualityOf(song, info, master)
        assertEquals(ModQuality.HiRes to "master", told.quality to told.level)
        assertEquals(limit, told.limit)
        assertNull(qualityOf(song, PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "exhigh")).level)
    }

    @Test
    fun outputsAreToldByKind() {
        assertEquals(ModOutput.Speaker, outputOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(ModOutput.Wired, outputOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals(ModOutput.Bluetooth, outputOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals(ModOutput.Usb, outputOf(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals(ModOutput.Other, outputOf(AudioDeviceInfo.TYPE_HDMI))
    }

    @Test
    fun theTimerSaysHowPlaybackWillStop() {
        assertEquals(ModSignal.Timer(null, 0L), timerOf(SleepTimerState()))
        val told = SleepTimerMode.entries.associateWith { timerOf(SleepTimerState(isActive = true, mode = it, remainingMillis = 5L, totalMillis = 10L)).mode }
        assertEquals(
            mapOf(
                SleepTimerMode.COUNTDOWN to ModTimer.Countdown, SleepTimerMode.COUNTDOWN_FINISH_CURRENT to ModTimer.CountdownThenSong,
                SleepTimerMode.FINISH_CURRENT to ModTimer.Song, SleepTimerMode.FINISH_PLAYLIST to ModTimer.Queue
            ),
            told
        )
        val running = SleepTimerState(isActive = true, mode = SleepTimerMode.COUNTDOWN, remainingMillis = 5L, totalMillis = 10L)
        assertEquals("a second less is no news", timerOf(running), timerOf(running.copy(remainingMillis = 4L)))
    }

    @Test
    fun aVpnIsJudgedByWhetherItIsMetered() {
        fun told(transport: Int, metered: Boolean) =
            networkOf({ it == transport }, { it == NetworkCapabilities.NET_CAPABILITY_NOT_METERED && !metered })
        assertEquals(ModSignal.Network(ModNetwork.Wifi, metered = true), told(NetworkCapabilities.TRANSPORT_WIFI, metered = true))
        assertEquals(ModSignal.Network(ModNetwork.Cellular, metered = false), told(NetworkCapabilities.TRANSPORT_CELLULAR, metered = false))
        assertEquals(ModSignal.Network(ModNetwork.Wifi, metered = false), told(NetworkCapabilities.TRANSPORT_ETHERNET, metered = false))
        assertEquals(ModSignal.Network(ModNetwork.Cellular, metered = true), told(NetworkCapabilities.TRANSPORT_VPN, metered = true))
        assertEquals(ModSignal.Network(ModNetwork.Wifi, metered = false), told(NetworkCapabilities.TRANSPORT_VPN, metered = false))
    }

    @Test
    fun plugsAndVolumesAreReadAsThePhoneMeansThem() {
        assertTrue(chargingAfter(Intent.ACTION_POWER_CONNECTED) { false })
        assertEquals(false, chargingAfter(Intent.ACTION_POWER_DISCONNECTED) { true })
        assertTrue(chargingAfter(null) { true })
        assertEquals(listOf(0, 50, 100), listOf(0, 8, 16).map { volumePercent(it, 0, 16) })
        assertEquals(0, volumePercent(1, 1, 15))
        assertEquals("a fixed volume", 0, volumePercent(3, 5, 5))
    }

    @Test
    fun songsAlreadyInTheQueueAreNotAddedAgain() {
        val more = listOf(song, song.copy(id = 2L), song.copy(id = 3L), song.copy(id = 2L))
        assertEquals(listOf(2L, 3L), newSongs(listOf(song), more).map(SongItem::id))
    }
}
