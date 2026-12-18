package moe.ouom.neriplayer.core.player.service

import android.content.Context
import android.media.AudioDeviceInfo
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimelineOwner
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationSource
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServiceModes
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@RunWith(AndroidJUnit4::class)
class PlaybackServicePlayerHostTest {
    @Test
    fun `presentation renders the injected song timeline when ColorOS lyrics are enabled`() {
        val song = SongItem(42L, "Song", "Artist", "netease", 0L, 60_000L, null)
        val host = MetadataPlayerHost(song)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = AndroidPlaybackServicePresentationSource(context, host)

        assertNull(source.metadata().colorOsLyricInfo)

        host.colorOsLockscreenLyricsEnabledFlow.value = true

        val metadata = source.metadata()
        assertEquals("current line", metadata.payload.lyric)
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, metadata.audioDeviceType)
        val colorOsMetadata = JSONObject(requireNotNull(metadata.colorOsLyricInfo))
        assertEquals("Song", colorOsMetadata.getString("songName"))
        assertEquals("[00:02.000]first\n", colorOsMetadata.getString("lyric"))
    }

    @Test
    fun `presentation combines the player shuffle and repeat modes`() = runTest {
        val host = MetadataPlayerHost(SongItem(42L, "Song", "Artist", "netease", 0L, 60_000L, null))
        val source = AndroidPlaybackServicePresentationSource(ApplicationProvider.getApplicationContext(), host)
        assertEquals(PlaybackServiceModes(false, Player.REPEAT_MODE_OFF), source.playbackModes().first())

        host.shuffleModeFlow.value = true
        host.repeatModeFlow.value = Player.REPEAT_MODE_ALL

        assertEquals(PlaybackServiceModes(true, Player.REPEAT_MODE_ALL), source.playbackModes().first())
    }

    @Test
    fun `adapter forwards explicit persistence position resume intent and delay`() {
        val scheduled = mutableListOf<Triple<Long, Boolean, Long>>()
        val previous = PlayerManager.statePersistence.replaceScheduleForTest { position, shouldResume, delay ->
            scheduled += Triple(position, shouldResume, delay)
        }
        try {
            PlayerManagerPlaybackServiceHostPort.scheduleStatePersist(
                positionMs = 1_234L,
                shouldResumePlayback = false,
                debounceMs = 0L,
            )

            assertEquals(listOf(Triple(1_234L, false, 0L)), scheduled)
        } finally {
            PlayerManager.statePersistence.replaceScheduleForTest(previous)
        }
    }

    @Test
    fun `metadata tracks a connected car independently of the wired playback route`() {
        val host = MetadataPlayerHost(SongItem(42L, "Song", "Artist", "netease", 0L, 60_000L, null))
        host.currentAudioDeviceFlow.value = AudioDevice("Wired", AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val source = AndroidPlaybackServicePresentationSource(ApplicationProvider.getApplicationContext(), host)
        val wired = source.metadata()
        assertEquals(false, wired.bluetoothOutputConnected)
        host.bluetoothOutputConnectedFlow.value = true
        assertEquals(wired.copy(bluetoothOutputConnected = true), source.metadata())
        host.bluetoothOutputConnectedFlow.value = false
        assertEquals(wired, source.metadata())
    }

    @Test
    fun `adapter returns the live player flow instance`() {
        assertSame(PlayerManager.nowPlaying.bluetoothOutputConnected, PlayerManagerPlaybackServiceHostPort.bluetoothOutputConnectedFlow)
        assertSame(PlayerManager.currentSongFlow, PlayerManagerPlaybackServiceHostPort.currentSongFlow)
        assertSame(
            PlayerManager.colorOsLyricTimelineFlow,
            PlayerManagerPlaybackServiceHostPort.colorOsLyricTimelineFlow,
        )
    }

    private class MetadataPlayerHost(song: SongItem) : PlaybackServicePlayerHost by mock(
        PlaybackServicePlayerHost::class.java,
        Answer<Any> { error("Unexpected playback host call ${it.method.name}") },
    ) {
        private val timelineOwner = ColorOsLyricTimelineOwner().apply {
            publish(begin(song.stableKey()), listOf(LyricEntry("first", 2_000L, 4_000L)), emptyList(), 0L)
        }

        override val currentSongFlow = MutableStateFlow<SongItem?>(song)
        override val shuffleModeFlow = MutableStateFlow(false)
        override val repeatModeFlow = MutableStateFlow(Player.REPEAT_MODE_OFF)
        override val bluetoothOutputConnectedFlow = MutableStateFlow(false)
        override val currentAudioDeviceFlow = MutableStateFlow<AudioDevice?>(
            AudioDevice("Headphones", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        )
        override val externalBluetoothLyricPayloadFlow = MutableStateFlow(ExternalBluetoothLyricPayload("current line"))
        override val colorOsLyricTimelineFlow = timelineOwner.timeline
        override val colorOsLockscreenLyricsEnabledFlow = MutableStateFlow(false)
        override val dynamicIslandLyricsEnabled = false
        override val externalBluetoothTranslationEnabled = false
    }
}
