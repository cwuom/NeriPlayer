package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkOwner
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.service.notification.ServiceWidgetLabels
import moe.ouom.neriplayer.core.player.service.notification.StatusBarLyricNotificationState
import android.content.Intent
import android.graphics.Bitmap
import android.media.session.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastController
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.mods.NowPlayingText
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackServicePresentationOwnerTest {
    @Test
    fun `transport intent without engine playback remains paused`() {
        val requested = playback(song()).copy(
            transportActive = true,
            playbackControlPlaying = true,
        )

        assertEquals(PlaybackState.STATE_PAUSED, resolveServicePlaybackState(requested))
        assertEquals(0.0f, servicePlaybackSpeed(resolveServicePlaybackState(requested), requested))
        assertFalse(servicePlaybackControlPlaying(requested))
    }

    @Test
    fun `playback state projection prioritizes buffering and room fallback`() {
        val idle = playback(null)
        val fallback = playback(song()).copy(playerSongPresent = false, roomPlaying = true)
        assertEquals(PlaybackState.STATE_PAUSED, resolveServicePlaybackState(idle))
        assertEquals(PlaybackState.STATE_BUFFERING, resolveServicePlaybackState(fallback))
        assertEquals(PlaybackState.STATE_BUFFERING, resolveServicePlaybackState(fallback.copy(transportActive = true)))
        assertEquals(PlaybackState.STATE_PLAYING, resolveServicePlaybackState(playback(song()).copy(enginePlaying = true)))
        assertEquals(PlaybackState.STATE_BUFFERING, resolveServicePlaybackState(fallback.copy(buffering = true)))
        assertEquals(8_000L, servicePlaybackPositionMs(fallback))
        assertEquals(2_000L, servicePlaybackPositionMs(fallback.copy(playerSongPresent = true)))
        assertEquals(2_000L, servicePlaybackPositionMs(idle))
        assertEquals(1.25f, servicePlaybackSpeed(PlaybackState.STATE_PLAYING, fallback))
        assertEquals(0.0f, servicePlaybackSpeed(PlaybackState.STATE_PAUSED, fallback))
        assertEquals(0, serviceFavoriteControlFingerprint(false, true))
        assertEquals(1, serviceFavoriteControlFingerprint(true, false))
        assertEquals(2, serviceFavoriteControlFingerprint(true, true))
    }

    @Test
    fun `buffering retains pause controls without reporting advancing playback`() {
        val buffering = playback(song()).copy(
            transportActive = true,
            buffering = true,
            playbackControlPlaying = true,
        )

        assertEquals(PlaybackState.STATE_BUFFERING, resolveServicePlaybackState(buffering))
        assertEquals(0.0f, servicePlaybackSpeed(resolveServicePlaybackState(buffering), buffering))
        assertTrue(servicePlaybackControlPlaying(buffering))
        assertFalse(servicePlaybackControlPlaying(buffering.copy(playbackControlPlaying = false)))
        assertTrue(servicePlaybackControlPlaying(playback(song()).copy(enginePlaying = true)))
    }

    @Test
    fun `external notification inputs reject unrelated media buttons and private share links`() {
        val current = song()
        assertNull(mediaButtonKeyEvent(null))
        val unrelated = mock(Intent::class.java)
        `when`(unrelated.action).thenReturn(Intent.ACTION_VIEW)
        assertNull(mediaButtonKeyEvent(unrelated))
        assertNull(resolveXiaomiIslandShare(null, "https://music.163.com/song?id=1"))
        assertNull(resolveXiaomiIslandShare(current, null))
        assertNull(resolveXiaomiIslandShare(current, "https://example.com/song"))
        assertEquals(
            current to "https://music.163.com/song?id=1",
            resolveXiaomiIslandShare(current, "https://music.163.com/song?id=1"),
        )
    }

    @Test
    fun `favorite refresh owns previous keys and reports only current song changes`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val owner = owner(source, backgroundScope)
        assertFalse(owner.refreshFavoriteSongKeys())
        source.favorites = setOf("another song")
        assertFalse(owner.refreshFavoriteSongKeys())
        source.favorites = setOf(current.stableKey())
        assertTrue(owner.refreshFavoriteSongKeys())
        assertFalse(owner.refreshFavoriteSongKeys())
        owner.resetFavoriteSongKeys()
        assertTrue(owner.refreshFavoriteSongKeys())
        source.favorites = emptySet()
        assertTrue(owner.refreshFavoriteSongKeys())
    }

    @Test
    fun `favorite controls require a ready playlist and noninteractive song`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val owner = owner(source, backgroundScope)

        assertFalse(owner.canToggleFavorite(null))
        assertTrue(owner.canToggleFavorite(current))
        val local = current.copy(mediaUri = "/music/local.mp3", localFilePath = "/music/local.mp3")
        source.currentPlayback = playback(local)
        source.localSong = true
        assertFalse(owner.canToggleFavorite(local))
        source.currentPlayback = playback(current)
        source.localSong = false
        source.playlistsReady = false
        assertFalse(owner.canToggleFavorite(current))
    }

    @Test
    fun `foreground notification publishes only a changed snapshot or forced refresh`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        val initialArtwork = artwork(null)
        val changedArtwork = artwork("content://covers/next.jpg")
        `when`(artwork.snapshotFor(current)).thenReturn(initialArtwork, initialArtwork, changedArtwork, changedArtwork)
        val owner = owner(source, backgroundScope, port, artwork)
        val lyricState = StatusBarLyricNotificationState(false, null)

        owner.updateNotification(false, false, lyricState, false)
        owner.updateNotification(false, true, lyricState, false)
        owner.updateNotification(false, true, lyricState, false)
        owner.updateNotification(false, true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()
        owner.updateNotification(true, true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(3, callCount(port, "publishNotification"))
        assertEquals(3, source.shareUrlRequests)
    }

    @Test
    fun `the notification shows what a mod wrote for this song`() = runTest {
        val current = song()
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(FakeSource(playback(current)), backgroundScope, port, artwork)
        fun shown(text: NowPlayingText?): Pair<String, String> {
            PlayerModSignals.nowPlayingText.value = text
            owner.updateNotification(true, true, StatusBarLyricNotificationState(false, null), false)
            // 连着来的通知隔半秒才发下一条
            advanceTimeBy(500L)
            runCurrent()
            val inputs = mockingDetails(port).invocations.last { it.method.name == "publishNotification" }.arguments[0]
            return (inputs as PlaybackServiceNotificationRenderInputs).let { it.title to it.text }
        }
        try {
            assertEquals("Song" to "Artist", shown(null))
            assertEquals("a line" to "more", shown(NowPlayingText(current.stableKey(), "a line", "more")))
            assertEquals("a line left out stays", "a line" to "Artist", shown(NowPlayingText(current.stableKey(), "a line", null)))
            assertEquals("Song" to "Artist", shown(NowPlayingText("another song", "a line", "more")))
        } finally {
            PlayerModSignals.nowPlayingText.value = null
        }
    }

    @Test
    fun `notification stops exposing pause for idle intent and keeps it while buffering`() = runTest {
        val current = song()
        val source = FakeSource(playback(current).copy(transportActive = true, playbackControlPlaying = true))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(source, backgroundScope, port, artwork)
        val lyricState = StatusBarLyricNotificationState(false, null)

        owner.updateNotification(false, true, lyricState, false)
        val pausedInputs = mockingDetails(port).invocations
            .last { it.method.name == "publishNotification" }.arguments[0] as PlaybackServiceNotificationRenderInputs
        assertFalse(pausedInputs.playbackControlPlaying)

        source.currentPlayback = source.currentPlayback.copy(buffering = true)
        owner.updateNotification(false, true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()
        val bufferingInputs = mockingDetails(port).invocations
            .last { it.method.name == "publishNotification" }.arguments[0] as PlaybackServiceNotificationRenderInputs
        assertTrue(bufferingInputs.playbackControlPlaying)
    }

    @Test
    fun `unchanged notification still publishes widget playback and buffering transitions`() = runTest {
        val current = song()
        val source = FakeSource(playback(current).copy(
            transportActive = true,
            enginePlaying = true,
            playbackControlPlaying = true,
        ))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(port.hasInstalledWidgets()).thenReturn(true)
        `when`(port.widgetLabels()).thenReturn(
            ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
        )
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(source, backgroundScope, port, artwork)
        val lyricState = StatusBarLyricNotificationState(false, null)

        owner.updateNotification(false, true, lyricState, false)
        owner.updateNotification(false, true, lyricState, false)
        source.currentPlayback = source.currentPlayback.copy(enginePlaying = false, buffering = true)
        owner.updateNotification(false, true, lyricState, false)
        owner.updateNotification(false, true, lyricState, false)
        source.currentPlayback = source.currentPlayback.copy(enginePlaying = true, buffering = false)
        owner.updateNotification(false, true, lyricState, false)

        val states = mockingDetails(port).invocations
            .filter { it.method.name == "publishWidget" }
            .map { it.arguments[0] as PlaybackWidgetState }
        assertEquals(listOf(true, false, true), states.map { it.isPlaying })
        assertEquals(listOf("Playing", "Buffering", "Playing"), states.map { it.status })
        assertTrue(states.all { it.showPauseAction })
        assertEquals(1, callCount(port, "publishNotification"))
        assertEquals(1, source.shareUrlRequests)
    }

    @Test
    fun `widget projection keeps its last state and respects force`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(port.hasInstalledWidgets()).thenReturn(true)
        `when`(port.widgetLabels()).thenReturn(
            ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
        )
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(source, backgroundScope, port, artwork)

        owner.updateWidget(false, false)
        owner.updateWidget(false, false)
        owner.updateWidget(true, false)

        assertEquals(2, callCount(port, "publishWidget"))
    }

    @Test
    fun `widgets prefer current media artwork and retain the notification thumbnail fallback`() = runTest {
        val media = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val thumbnail = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        try {
            listOf(
                PlaybackArtworkSnapshot("cover", media, thumbnail, true, true, false) to media,
                PlaybackArtworkSnapshot("cover", media, thumbnail, false, true, true) to thumbnail,
                PlaybackArtworkSnapshot("cover", null, thumbnail, false, true, false) to thumbnail,
                PlaybackArtworkSnapshot(null, null, null, false, false, false) to null,
            ).forEach { (snapshot, expected) ->
                val current = song()
                val source = FakeSource(playback(current))
                val port = mock(PlaybackServicePresentationPort::class.java)
                val artwork = mock(PlaybackArtworkOwner::class.java)
                `when`(port.hasInstalledWidgets()).thenReturn(true)
                `when`(port.widgetLabels()).thenReturn(
                    ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
                )
                `when`(artwork.snapshotFor(current)).thenReturn(snapshot)

                owner(source, backgroundScope, port, artwork).updateWidget(true, false)

                val published = mockingDetails(port).invocations.single { it.method.name == "publishWidget" }
                assertSame(expected, published.arguments[1])
            }
        } finally {
            media.recycle()
            thumbnail.recycle()
        }
    }

    @Test
    fun `speed changes reach widgets once and position changes stay partial`() = runTest {
        val current = song()
        val source = FakeSource(playback(current).copy(enginePlaying = true, playbackSpeed = 1f))
        val full = mutableListOf<Float>()
        val partial = mutableListOf<Float>()
        val port = object : PlaybackServicePresentationPort by mock(PlaybackServicePresentationPort::class.java) {
            override fun hasInstalledWidgets() = true
            override fun widgetLabels() = ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
            override fun publishWidget(state: PlaybackWidgetState, artwork: Bitmap?) {
                full += state.playbackSpeed
            }
            override fun publishWidgetProgress(state: PlaybackWidgetState) {
                partial += state.playbackSpeed
            }
        }
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(source, backgroundScope, port, artwork)

        for (speed in listOf(1f, 0.5f, 2f, 1f)) {
            source.currentPlayback = source.currentPlayback.copy(playbackSpeed = speed)
            owner.updateWidget(false, false)
            owner.updateWidget(false, false)
            source.currentPlayback = source.currentPlayback.copy(playerPositionMs = source.currentPlayback.playerPositionMs + 1_000L)
            owner.updateWidgetProgress(false)
        }
        assertEquals(listOf(1f, 0.5f, 2f, 1f), full)
        assertEquals(full, partial)
    }

    @Test
    fun `widgets use normal speed while casting and restore the latest local speed`() = runTest {
        val current = song()
        val source = FakeSource(playback(current).copy(enginePlaying = true, playbackSpeed = 0.5f))
        val speeds = mutableListOf<Float>()
        val port = object : PlaybackServicePresentationPort by mock(PlaybackServicePresentationPort::class.java) {
            override fun hasInstalledWidgets() = true
            override fun widgetLabels() = ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
            override fun publishWidget(state: PlaybackWidgetState, artwork: Bitmap?) { speeds += state.playbackSpeed }
            override fun publishWidgetProgress(state: PlaybackWidgetState) { speeds += state.playbackSpeed }
        }
        val owner = owner(source, backgroundScope, port, lyricArtwork(current))
        val state = MutableStateFlow(DlnaCastState())
        val previous = DlnaCastManager.replaceForTest(DlnaCastController(state))
        try {
            owner.updateWidget(false, false)
            state.value = DlnaCastState(
                activeDevice = DlnaDevice("uuid:test", "Renderer", "http://127.0.0.1/desc.xml", "127.0.0.1"),
                connectionStatus = DlnaConnectionStatus.CONNECTED
            )
            owner.updateWidget(false, false)
            source.currentPlayback = source.currentPlayback.copy(playbackSpeed = 2f)
            owner.updateWidget(false, false)
            owner.updateWidgetProgress(false)
            state.value = DlnaCastState()
            owner.updateWidget(false, false)
            assertEquals(listOf(0.5f, 1f, 1f, 2f), speeds)
        } finally {
            DlnaCastManager.replaceForTest(previous)
        }
    }

    @Test
    fun `a seek refreshes a variable speed widget at once and steady playback stays throttled`() = runTest {
        val current = song()
        val source = FakeSource(playback(current).copy(enginePlaying = true, playbackSpeed = 2f))
        var now = 60_000L
        val port = object : PlaybackServicePresentationPort by mock(PlaybackServicePresentationPort::class.java) {
            override fun hasInstalledWidgets() = true
            override fun widgetLabels() = ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
            override fun elapsedRealtime() = now
        }
        val owner = owner(source, backgroundScope, port, lyricArtwork(current))
        owner.updateWidget(false, false)
        owner.shouldRefreshWidgetProgress(28_000L)
        fun after(passedMs: Long, positionMs: Long): Boolean {
            now += passedMs
            return owner.shouldRefreshWidgetProgress(positionMs)
        }

        assertFalse(after(1_000L, 30_000L))
        assertTrue("forward seek", after(80L, 120_000L))
        assertFalse(after(1_000L, 122_000L))
        assertTrue("backward seek", after(80L, 40_000L))
        assertFalse("late background callback", after(5_000L, 50_000L))
        assertTrue("next ten seconds", after(3_000L, 56_000L))
        assertFalse(after(80L, 56_160L))
    }

    @Test
    fun `widget progress switches between full and partial updates`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = mock(PlaybackArtworkOwner::class.java)
        `when`(port.hasInstalledWidgets()).thenReturn(true)
        `when`(port.widgetLabels()).thenReturn(
            ServiceWidgetLabels("NeriPlayer", "Idle", "Buffering", "Playing", "Paused", "Ready")
        )
        `when`(artwork.snapshotFor(current)).thenReturn(artwork(null))
        val owner = owner(source, backgroundScope, port, artwork)

        assertTrue(owner.shouldRefreshWidgetProgress(0L))
        owner.updateWidgetProgress(false)
        assertFalse(owner.shouldRefreshWidgetProgress(1_000L))
        owner.updateWidgetProgress(false)
        source.currentPlayback = source.currentPlayback.copy(transportActive = true, enginePlaying = true)
        owner.updateWidgetProgress(false)
        owner.updateWidgetProgress(false)

        assertEquals(2, callCount(port, "publishWidget"))
        assertEquals(1, callCount(port, "publishWidgetProgress"))
    }

    @Test
    fun `only bluetooth connection changes republish forced lyrics without a route or lyric change`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        source.lyric = ExternalBluetoothLyricPayload("line", "translated")
        val owner = owner(source, backgroundScope, artwork = lyricArtwork(current))
        assertTrue(owner.updateMetadata(null))
        assertFalse(owner.updateMetadata(null))
        source.connected = true
        assertTrue(owner.updateMetadata(null))
        assertFalse(owner.updateMetadata(null))
        assertTrue(owner.updateMetadata(true))
        assertTrue(owner.updateMetadata(false))
        source.connected = false
        assertTrue(owner.updateMetadata(null))
    }

    @Test
    fun `lyric metadata changes repost the notification once while the screen is on`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val artwork = lyricArtwork(current)
        val owner = owner(source, backgroundScope, port, artwork)
        val lyricState = StatusBarLyricNotificationState(false, null)
        owner.updateNotification(false, true, lyricState, false)

        source.lyric = ExternalBluetoothLyricPayload("first line")
        owner.refreshLyricMetadata(true, true, lyricState, false)
        owner.refreshLyricMetadata(true, true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()
        source.lyric = ExternalBluetoothLyricPayload("second line")
        owner.refreshLyricMetadata(true, true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(2, callCount(port, "setMetadata"))
        assertEquals(3, callCount(port, "publishNotification"))
    }

    @Test
    fun `screen off defers the lyric repost until the screen turns on`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val owner = owner(source, backgroundScope, port, lyricArtwork(current))
        val lyricState = StatusBarLyricNotificationState(false, null)
        owner.updateNotification(false, true, lyricState, false)

        source.lyric = ExternalBluetoothLyricPayload("first line")
        owner.refreshLyricMetadata(false, true, lyricState, false)
        source.lyric = ExternalBluetoothLyricPayload("second line")
        owner.refreshLyricMetadata(false, true, lyricState, false)
        assertEquals(1, callCount(port, "publishNotification"))

        owner.onScreenInteractive(true, lyricState, false)
        owner.onScreenInteractive(true, lyricState, false)
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(2, callCount(port, "publishNotification"))
    }

    @Test
    fun `flyme status bar lyrics keep their own per line notification`() = runTest {
        val current = song()
        val source = FakeSource(playback(current))
        val port = mock(PlaybackServicePresentationPort::class.java)
        val owner = owner(source, backgroundScope, port, lyricArtwork(current))
        val flymeState = StatusBarLyricNotificationState(true, "line")
        owner.updateNotification(false, true, flymeState, false)

        source.lyric = ExternalBluetoothLyricPayload("first line")
        owner.refreshLyricMetadata(true, true, flymeState, false)

        assertEquals(1, callCount(port, "setMetadata"))
        assertEquals(1, callCount(port, "publishNotification"))
    }

    @Test
    fun `floating lyrics action persists the selected state in the owner scope`() = runTest {
        val source = FakeSource(playback(null))
        val owner = owner(source, backgroundScope)

        owner.applyFloatingLyricsExternalAction(currentEnabled = false, legacyHideAction = false)
        owner.applyFloatingLyricsExternalAction(currentEnabled = true, legacyHideAction = true)
        runCurrent()

        assertEquals(listOf(true, false), source.floatingLyricsWrites)
    }

    private fun owner(
        source: FakeSource,
        scope: CoroutineScope,
        port: PlaybackServicePresentationPort = mock(PlaybackServicePresentationPort::class.java),
        artwork: PlaybackArtworkOwner = mock(PlaybackArtworkOwner::class.java),
    ) = PlaybackServicePresentationOwner(source, port, artwork, scope)

    private fun playback(song: SongItem?) = PlaybackServicePlaybackSnapshot(
        song = song,
        playerSongPresent = song != null,
        playerPositionMs = 2_000L,
        roomPositionMs = 8_000L,
        buffering = false,
        transportActive = false,
        enginePlaying = false,
        roomPlaying = false,
        playbackControlPlaying = false,
        audioRouteMuted = false,
        playbackSpeed = 1.25f,
    )

    private fun song() = SongItem(
        id = 1,
        name = "Song",
        artist = "Artist",
        album = "Album",
        albumId = 1,
        durationMs = 10_000,
        coverUrl = null,
    )

    private fun artwork(source: String?) = PlaybackArtworkSnapshot(source, null, null, false, false, false)

    private fun lyricArtwork(song: SongItem): PlaybackArtworkOwner = mock(PlaybackArtworkOwner::class.java).also {
        `when`(it.snapshotFor(song)).thenReturn(artwork(null))
        `when`(it.observe(song)).thenReturn(artwork(null))
    }

    private fun callCount(port: PlaybackServicePresentationPort, method: String): Int =
        mockingDetails(port).invocations.count { it.method.name == method }

    private class FakeSource(var currentPlayback: PlaybackServicePlaybackSnapshot) : PlaybackServicePresentationSource {
        var favorites: Set<String> = emptySet()
        var playlistsReady = true
        var localSong = false
        val floatingLyricsWrites = mutableListOf<Boolean>()
        var shareUrlRequests = 0
        var lyric = ExternalBluetoothLyricPayload()

        override fun playback() = currentPlayback
        var connected = false
        override fun metadata() = PlaybackServiceMetadataInputs(
            lyric, null, lyric.lyric != null, bluetoothOutputConnected = connected,
        )
        override fun timer() = PlaybackServiceTimerInputs(SleepTimerState(), "")
        override fun favoriteSongKeys() = favorites
        override fun localPlaylistsReady() = playlistsReady
        override fun isLocalSong(song: SongItem) = localSong
        override fun shareUrl(song: SongItem): String? {
            shareUrlRequests++
            return null
        }
        override suspend fun setFloatingLyricsEnabled(enabled: Boolean) {
            floatingLyricsWrites += enabled
        }
    }
}
