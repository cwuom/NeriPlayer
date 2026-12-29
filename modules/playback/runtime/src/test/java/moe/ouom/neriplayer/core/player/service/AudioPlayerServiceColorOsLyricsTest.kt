package moe.ouom.neriplayer.core.player.service

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkOwner
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.service.notification.ServiceWidgetLabels
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationSource
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServiceNotificationRenderInputs
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServicePlaybackSnapshot
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServicePresentationOwner
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServicePresentationPort
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServicePresentationSource
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioPlayerServiceColorOsLyricsTest {
    @Test
    fun `widget progress follows elapsed time at variable speeds and media buckets at normal speed`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val previousPosition = PlayerManager.playbackPositionFlow.value
        try {
            for (speed in listOf(0.25f, 2f, 1f)) {
                PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 0L)
                val start = testScheduler.currentTime
                Fixture(backgroundScope, speed) { testScheduler.currentTime - start }.use { fixture ->
                    fixture.start()
                    runCurrent()
                    val full = fixture.fullWidgets
                    fixture.progress.clear()
                    for (second in 1..30) {
                        advanceTimeBy(1_000L)
                        PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, (second * 1_000 * speed).toLong())
                        runCurrent()
                    }
                    assertEquals(full, fixture.fullWidgets)
                    val expected = when (speed) {
                        0.25f -> listOf(2_000L, 5_000L, 7_000L)
                        2f -> listOf(20_000L, 40_000L, 60_000L)
                        else -> listOf(15_000L, 30_000L)
                    }
                    assertEquals("speed=$speed", expected, fixture.progress)
                    fixture.resumeNormalSpeed()
                    val position = PlayerManager.playbackPositionFlow.value
                    PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, position + 1_000L)
                    runCurrent()
                    assertEquals("same media bucket after returning to 1x", expected, fixture.progress)
                }
            }
        } finally {
            PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `widget progress rests while the screen is off and catches up once when it turns on`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val previousPosition = PlayerManager.playbackPositionFlow.value
        fun playTo(seconds: IntRange) = seconds.forEach { second ->
            PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, second * 1_000L)
            runCurrent()
        }
        try {
            PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 0L)
            Fixture(backgroundScope, widgetSpeed = 1f).use { fixture ->
                fixture.start()
                runCurrent()
                fixture.progress.clear()

                fixture.screenInteractive(false)
                playTo(1..50)
                assertEquals("nobody sees the progress bar", emptyList<Long>(), fixture.progress)

                fixture.screenInteractive(true)
                runCurrent()
                assertEquals("one refresh with the current position", listOf(50_000L), fixture.progress)

                playTo(51..60)
                assertEquals("regular refreshes go on", listOf(50_000L, 60_000L), fixture.progress)

                // 熄屏时换了歌，亮屏时新歌正好也放到一分钟出头
                fixture.screenInteractive(false)
                fixture.changeSong(SongItem(7_300_002L, "Longer song", "Artist", "Album", 0L, 180_000L, null))
                playTo(0..64)
                fixture.screenInteractive(true)
                runCurrent()
                assertEquals("the new song does not stay at its start", listOf(50_000L, 60_000L, 64_000L), fixture.progress)
            }
        } finally {
            PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `ColorOS-only timeline updates repost metadata while Bluetooth payload stays unchanged`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            Fixture(backgroundScope).use { fixture ->
                fixture.start()
                runCurrent()
                val initialNotifications = fixture.notifications
                val bluetoothPayload = PlayerManager.externalBluetoothLyricPayloadFlow.value

                fixture.publish("first")
                advanceTimeBy(500L)
                runCurrent()

                assertEquals("[00:01.000]first\n", JSONObject(requireNotNull(fixture.metadata.last().getString("lyricInfo"))).getString("lyric"))
                assertEquals(bluetoothPayload, PlayerManager.externalBluetoothLyricPayloadFlow.value)
                assertEquals(initialNotifications + 1, fixture.notifications)

                PlayerManager.playerPreferences.setColorOsLockscreenLyricsEnabled(false)
                advanceTimeBy(500L)
                runCurrent()
                assertNull(fixture.metadata.last().getString("lyricInfo"))
                assertEquals(initialNotifications + 2, fixture.notifications)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `ColorOS timeline changes defer one repost until the screen becomes interactive`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            Fixture(backgroundScope).use { fixture ->
                fixture.start()
                runCurrent()
                val initialNotifications = fixture.notifications
                fixture.screenInteractive(false)

                fixture.publish("first")
                runCurrent()
                fixture.publish("second")
                runCurrent()
                assertEquals(initialNotifications, fixture.notifications)
                fixture.screenInteractive(true)
                fixture.screenInteractive(true)
                advanceTimeBy(500L)
                runCurrent()

                assertEquals("[00:01.000]second\n", JSONObject(requireNotNull(fixture.metadata.last().getString("lyricInfo"))).getString("lyric"))
                assertEquals(initialNotifications + 1, fixture.notifications)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `foreground failure cleanup unregisters the noisy receiver before setup runs again`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            Fixture(backgroundScope).use { fixture ->
                val before = noisyReceivers()
                fixture.start()
                runCurrent()
                assertEquals(before + 1, noisyReceivers())

                fixture.failForegroundPromotion()
                assertEquals(before, noisyReceivers())

                fixture.start()
                runCurrent()
                assertEquals("a retried setup keeps one registration", before + 1, noisyReceivers())
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun noisyReceivers(): Int = shadowOf(RuntimeEnvironment.getApplication())
        .getReceiversForIntent(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        .size

    private class Fixture(
        scope: CoroutineScope,
        private var widgetSpeed: Float? = null,
        elapsedMs: () -> Long = { 0L },
    ) : AutoCloseable {
        private val previousSong = PlayerManager.currentSongFlow.value
        private val previousEnabled = PlayerManager.playerPreferences.colorOsLockscreenLyricsEnabled
        private val previousQueue = PlayerManager.currentQueueSnapshot()
        private val previousEnvironment = PlayerDependencies.replaceForTest(null)
        private var song = SongItem(7_300_001L, "Song", "Artist", "Album", 0L, 60_000L, null)
        private val artwork = mock(PlaybackArtworkOwner::class.java)
        private val service: AudioPlayerService
        val metadata = mutableListOf<MediaMetadata>()
        val progress = mutableListOf<Long>()
        var fullWidgets = 0
            private set
        var notifications = 0
            private set

        init {
            val settings = mock(SettingsRepository::class.java)
            `when`(settings.playbackServiceIdleShutdownMinutesFlow).thenReturn(emptyFlow())
            `when`(settings.usbDeviceAttachHandlingEnabledFlow).thenReturn(emptyFlow())
            `when`(settings.statusBarLyricsEnabledFlow).thenReturn(emptyFlow())
            `when`(settings.floatingLyricsPreferencesFlow).thenReturn(emptyFlow())
            val repositories = mock(PlayerRepositoryDependencies::class.java)
            `when`(repositories.settingsRepo).thenReturn(settings)
            val downloads = mock(PlayerDownloadAccess::class.java)
            `when`(downloads.downloadPresenceVersion).thenReturn(MutableStateFlow(0))
            PlayerTestEnvironment.install(repositories = repositories, downloads = downloads)
            changeSong(song)
            PlayerManager.playerPreferences.setColorOsLockscreenLyricsEnabled(true)
            PlayerManager.externalLyricOutput.colorOsLyricTimelineOwner.begin(null)
            service = Robolectric.buildService(AudioPlayerService::class.java).get()
            val source = object : PlaybackServicePresentationSource by AndroidPlaybackServicePresentationSource(service) {
                override fun playback() = PlaybackServicePlaybackSnapshot(
                    song, true, PlayerManager.playbackPositionFlow.value, 0L, false, false,
                    widgetSpeed != null, false, false, false, widgetSpeed ?: 1f,
                )
            }
            val port = object : PlaybackServicePresentationPort by mock(PlaybackServicePresentationPort::class.java) {
                override fun elapsedRealtime() = elapsedMs()
                override fun hasInstalledWidgets() = widgetSpeed != null
                override fun widgetLabels() = ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
                override fun publishWidget(state: PlaybackWidgetState, artwork: Bitmap?) { fullWidgets++ }
                override fun publishWidgetProgress(state: PlaybackWidgetState) { progress += state.positionMs }
                override fun setMetadata(metadata: MediaMetadata) { this@Fixture.metadata += metadata }
                override fun publishNotification(inputs: PlaybackServiceNotificationRenderInputs) { notifications++ }
                override fun localizedString(resId: Int, arg: String?) = "action"
            }
            service.presentationOwnerDelegate = lazy { PlaybackServicePresentationOwner(source, port, artwork, scope) }
            service.isForegroundStarted = true
        }

        fun start() {
            assertFalse(service.playerRuntimeReady)
            service.finishPlayerRuntimeSetup()
        }

        fun changeSong(next: SongItem) {
            val emptyArtwork = PlaybackArtworkSnapshot(null, null, null, false, false, false)
            `when`(artwork.observe(next)).thenReturn(emptyArtwork)
            `when`(artwork.snapshotFor(next)).thenReturn(emptyArtwork)
            song = next
            PlayerManager.nowPlaying.publishCurrentSong(next)
            PlayerManager.publishCurrentQueue(listOf(next), 0)
        }

        fun resumeNormalSpeed() {
            widgetSpeed = 1f
            service.presentationOwnerDelegate.value.updateWidget(false, false)
        }

        fun publish(text: String) {
            val owner = PlayerManager.externalLyricOutput.colorOsLyricTimelineOwner
            val request = owner.begin(song.stableKey())
            assertTrue(owner.publish(request, listOf(LyricEntry(text, 1_000L, 2_000L)), emptyList(), 0L))
        }

        fun screenInteractive(interactive: Boolean) = service.onScreenInteractiveChanged(interactive)

        fun failForegroundPromotion() =
            service.releaseServiceResourcesAfterForegroundFailure("test", preservePlayerRuntime = true)

        override fun close() {
            service.serviceScope.cancel()
            service.unregisterNoisyReceiverForDestroy()
            PlayerManager.externalLyricOutput.colorOsLyricTimelineOwner.begin(null)
            PlayerManager.nowPlaying.publishCurrentSong(previousSong)
            PlayerManager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
            PlayerManager.playerPreferences.setColorOsLockscreenLyricsEnabled(previousEnabled)
            PlayerDependencies.replaceForTest(previousEnvironment)
        }
    }
}
