package moe.ouom.neriplayer.core.player

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.dlna.playback.PlayerManagerDlnaPlaybackBridgePort
import moe.ouom.neriplayer.core.player.heartbeat.PlayerManagerPlaybackHeartbeatPort
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerManagerOutputSettingsObserversPort
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackPlayerErrorPort
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackPlayerListenerPort
import moe.ouom.neriplayer.core.player.hold.PlayerManagerHeldPlaybackPort
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeOwner
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerLocalSongAssetWriterPort
import moe.ouom.neriplayer.core.player.persistence.PlayerManagerPlaybackQueueCommandsPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongCustomMetadataPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongLyricPersistencePort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongMetadataPublicationPort
import moe.ouom.neriplayer.core.player.persistence.PlayerManagerStatePersistencePort
import moe.ouom.neriplayer.core.player.playback.seek.PlayerManagerPlaybackSeekPort
import moe.ouom.neriplayer.core.player.service.lifecycle.PlayerManagerPlaybackServiceRestartPort
import moe.ouom.neriplayer.core.player.url.PlayerManagerListenTogetherStreamsPort
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lan.LanGuestPlaybackSnapshot
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerManagerPlaybackBehaviorSettingsPort
import moe.ouom.neriplayer.core.player.lyrics.PlayerManagerLyricOffsetEditorPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerLocalMetadataBaselinePort
import moe.ouom.neriplayer.core.player.playback.PlayerManagerLateLongFormResumePort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.PlayerManagerPlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerSongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.playlist.PlayerManagerCurrentSongFavoritesPort
import moe.ouom.neriplayer.core.player.report.AppPlatformPlayHistoryPort
import moe.ouom.neriplayer.core.player.resolver.netease.PlayerManagerNeteaseFallbackResolverPort
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.url.cache.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.core.player.url.PlayerManagerPlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.refresh.PlayerManagerPlaybackUrlRefreshPort
import moe.ouom.neriplayer.core.player.url.PlayerManagerServerPlaybackPort
import moe.ouom.neriplayer.core.player.url.PlayerManagerStoragePermissionEventsPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerLeafPortsTest {
    private val player = PlayerManager
    private val song = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 1L,
        durationMs = 120_000L, coverUrl = null
    )

    @Test
    fun `localized messages and favorite initialization reach the facade`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val previousApp = player.engine.applicationForTest
        val previousInitialization = player.engine.initializationInProgress
        player.engine.installForTest(application = application, initializationInProgress = true)
        try {
            val resId = android.R.string.ok
            val expected = player.getLocalizedString(resId)
            PlayerManagerCurrentSongFavoritesPort.ensureInitialized()
            assertTrue(PlayerManagerCurrentSongFavoritesPort.debugStackHint().isNotBlank())
            assertEquals(expected, PlayerManagerCurrentSongFavoritesPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerNeteaseFallbackResolverPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerServerPlaybackPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerStoragePermissionEventsPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerPlaybackUrlEventsPort.getLocalizedString(resId))
        } finally {
            player.engine.installForTest(application = previousApp, initializationInProgress = previousInitialization)
        }
    }

    @Test
    fun `a song the user just chose is still played when the old one fails and pauses itself`() {
        val previousApp = player.engine.applicationForTest
        val previousInitialization = player.engine.initializationInProgress
        player.engine.installForTest(
            application = ApplicationProvider.getApplicationContext<Application>(), initializationInProgress = true
        )
        try {
            // 大屏等待歌单加载时，控制版本一变就放弃这次点播
            val chosen = player.localControlVersion.value
            PlayerManagerServerPlaybackPort.pause()
            PlayerManagerPlaybackPlayerErrorPort.pause()
            assertEquals("the waiting request was dropped", chosen, player.localControlVersion.value)
            player.pause()
            assertEquals("a pause by the user must drop it", chosen + 1, player.localControlVersion.value)
        } finally {
            player.engine.installForTest(application = previousApp, initializationInProgress = previousInitialization)
        }
    }

    @Test
    fun `source ports publish through the current session's event channel`() = runTest {
        val previousScope = player.ioScope
        player.runtimeSession.installForTest(ioScope = backgroundScope)
        try {
            val serverError = PlayerEvent.ShowError("server")
            val serverEvent = async(start = CoroutineStart.UNDISPATCHED) { player.playerEventFlow.first() }
            PlayerManagerServerPlaybackPort.postPlayerEvent(serverError)
            assertEquals(serverError, serverEvent.await())

            val storageError = PlayerEvent.ShowError("storage")
            val storageEvent = async(start = CoroutineStart.UNDISPATCHED) { player.playerEventFlow.first() }
            PlayerManagerStoragePermissionEventsPort.postPlayerEvent(storageError)
            assertEquals(storageError, storageEvent.await())

            val resolverError = PlayerEvent.ShowError("resolver")
            val resolverEvent = async(start = CoroutineStart.UNDISPATCHED) { player.playerEventFlow.first() }
            PlayerManagerPlaybackUrlEventsPort.postPlayerEvent(resolverError)
            assertEquals(resolverError, resolverEvent.await())
        } finally {
            player.runtimeSession.installForTest(ioScope = previousScope)
        }
    }

    @Test
    fun `URL refresh port publishes the resumed local playback command`() = runTest {
        val emitted = async(start = CoroutineStart.UNDISPATCHED) { player.playbackCommandFlow.first() }
        PlayerManagerPlaybackUrlRefreshPort.emitPlaybackCommand("PLAY", PlaybackCommandSource.LOCAL, 2_400L, 3)
        val command = emitted.await()
        assertEquals("PLAY", command.type)
        assertEquals(PlaybackCommandSource.LOCAL, command.source)
        assertEquals(2_400L, command.positionMs)
        assertEquals(3, command.currentIndex)
    }

    @Test
    fun `listener port applies repeat mode to the attached engine`() {
        val previousPlayer = player.engine.playerForTest
        val previousSetting = player.nowPlaying.repeatModeSetting
        val enginePlayer = mock(ExoPlayer::class.java)
        `when`(enginePlayer.repeatMode).thenReturn(Player.REPEAT_MODE_ALL)
        player.engine.installForTest(player = enginePlayer)
        player.nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_OFF)
        try {
            PlayerManagerPlaybackPlayerListenerPort.syncExoRepeatMode()
            verify(enginePlayer).setRepeatMode(Player.REPEAT_MODE_OFF)
        } finally {
            player.nowPlaying.updateRepeatModeSetting(previousSetting)
            player.engine.installForTest(player = previousPlayer)
        }
    }

    @Test
    fun `error port routes track end through the existing deduplication gate`() {
        val previousPlayer = player.engine.playerForTest
        val previousAttempt = player.playbackAttempt.snapshotForTest()
        val previousSetting = player.nowPlaying.repeatModeSetting
        val enginePlayer = mock(ExoPlayer::class.java)
        `when`(enginePlayer.currentMediaItem).thenReturn(MediaItem.Builder().setMediaId("recent").build())
        player.engine.installForTest(player = enginePlayer)
        player.nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_OFF)
        player.playbackAttempt.recordTrackEndHandled("recent", 0L)
        try {
            PlayerManagerPlaybackPlayerErrorPort.handleTrackEndedIfNeeded("error_port_test")
            verify(enginePlayer).getCurrentMediaItem()
            assertEquals("recent", player.playbackAttempt.lastHandledTrackEndKey)
        } finally {
            player.playbackAttempt.restoreForTest(previousAttempt)
            player.nowPlaying.updateRepeatModeSetting(previousSetting)
            player.engine.installForTest(player = previousPlayer)
        }
    }

    @Test
    fun `storage cache maintenance sees the effective offline media key`() {
        val media = player.currentMedia
        val previousUrl = media.mediaUrl.value
        media.publishMediaUrl("${OFFLINE_CACHE_URL_PREFIX}recent-song")
        try {
            assertEquals("recent-song", player.playbackUrlCache.currentPlaybackCacheKeyForRecovery())
        } finally {
            media.publishMediaUrl(previousUrl)
        }
    }

    @Test
    fun `persistence ports respect the existing LAN guest guard`() = runTest {
        val previous = LanPlaybackBinding.guestPlayback
        LanPlaybackBinding.guestPlayback = LanGuestPlaybackSnapshot.capture()
        try {
            PlayerManagerLyricOffsetEditorPort.persistState()
            PlayerManagerPlaybackBehaviorSettingsPort.persistState()
            assertTrue(LanPlaybackBinding.guestPlayback != null)
        } finally {
            LanPlaybackBinding.guestPlayback = previous
        }
    }

    @Test
    fun `late resume carries the requested position through the playback policy`() {
        assertEquals(
            3_200L,
            PlayerManagerLateLongFormResumePort.resolveRememberedLongFormPlaybackStartPosition(
                song, requestedPositionMs = 3_200L, allowRememberedPosition = false
            )
        )
    }

    @Test
    fun `metadata port resolves a downloaded sidecar target`() = runTest {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val previousApplication = player.engine.applicationForTest
        val downloads = mock(PlayerDownloadAccess::class.java)
        val uri = "content://test.media/download.flac"
        `when`(downloads.getLocalPlaybackUri(application, song)).thenReturn(uri)
        PlayerTestEnvironment.install(downloads = downloads)
        player.engine.installForTest(application = application)
        try {
            val target = PlayerManagerLocalMetadataBaselinePort.resolveLocalSidecarWriteSong(song)
            assertEquals(uri, target?.mediaUri)
            assertEquals("download.flac", target?.localFileName)
        } finally {
            player.engine.installForTest(application = previousApplication)
            PlayerTestEnvironment.reset()
        }
    }

    @Test
    fun `history authentication uses the injected platform clients`() = runTest {
        val netease = mock(NeteaseClient::class.java)
        val bili = mock(BiliClient::class.java)
        `when`(netease.hasLogin()).thenReturn(true)
        `when`(bili.hasPlayHistoryLogin()).thenReturn(false)
        val port = AppPlatformPlayHistoryPort({ netease }, { bili }, { "一加 15" }, { null })

        assertTrue(port.neteaseSignedIn())
        assertFalse(port.biliSignedIn())
    }

    @Test
    fun `netease scrobbles carry the phone's own device name`() = runTest {
        val netease = mock(NeteaseClient::class.java)
        val port = AppPlatformPlayHistoryPort({ netease }, { mock(BiliClient::class.java) }, { "一加 15" }, { null })

        port.scrobbleNetease(songId = 186016L, listenedSec = 200L, durationSec = 269L, completed = true)

        // 挂起函数的续体参数每次都不同，直接看实际调用的前五个参数
        val call = mockingDetails(netease).invocations.single { it.method.name == "scrobbleSongCancellable" }
        assertEquals(listOf<Any>(186016L, 200L, 269L, true, "一加 15"), call.arguments.take(5))
    }

    @Test
    fun `server scrobbles go to the injected subsonic repository`() = runTest {
        val repository = mock(SubsonicRepository::class.java)
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-42")
        val netease = { mock(NeteaseClient::class.java) }
        val bili = { mock(BiliClient::class.java) }

        AppPlatformPlayHistoryPort(netease, bili, { "一加 15" }, { repository })
            .scrobbleServer(ref, timeMs = 1_765_000_000_000L)
        // 宿主没有注入音乐服务器仓库时静默跳过
        AppPlatformPlayHistoryPort(netease, bili, { "一加 15" }, { null })
            .scrobbleServer(ref, timeMs = 1_765_000_000_000L)

        val call = mockingDetails(repository).invocations.single { it.method.name == "scrobble" }
        assertEquals(listOf<Any>(ref, 1_765_000_000_000L, true), call.arguments.take(3))
    }

    @Test
    fun `stream network and renderer messages use the player locale`() {
        val previous = player.engine.applicationForTest
        player.engine.installForTest(application = ApplicationProvider.getApplicationContext<Application>())
        try {
            val resId = android.R.string.ok
            val expected = player.getLocalizedString(resId)
            assertEquals(expected, PlayerManagerListenTogetherStreamsPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerHeldPlaybackPort.getLocalizedString(resId))
            assertEquals(expected, PlayerManagerDlnaPlaybackBridgePort.getLocalizedString(resId))
        } finally {
            player.engine.installForTest(application = previous)
        }
    }

    @Test
    fun `player commands and metadata ports reach the current session`() {
        assertTrue(PlayerManagerPlaybackQueueCommandsPort.debugStackHint().isNotBlank())
        assertTrue(PlayerManagerPlaybackSeekPort.debugStackHint().isNotBlank())
        assertTrue(PlayerManagerStatePersistencePort.debugStackHint().isNotBlank())
        assertTrue(PlayerManagerSongCustomMetadataPort.debugStackHint().isNotBlank())

        val previousSong = player.currentSongFlow.value
        player.nowPlaying.publishCurrentSong(song)
        try {
            assertTrue(PlayerManagerLocalSongAssetWriterPort.isCurrentSong(song))
            assertTrue(PlayerManagerSongMetadataPublicationPort.isCurrentSong(song))
            assertTrue(PlayerManagerSongLyricPersistencePort.isCurrentSong(song))
        } finally {
            player.nowPlaying.publishCurrentSong(previousSong)
        }
    }

    @Test
    fun `service restart and output observers read the current transport`() {
        assertEquals(
            player.isTransportActiveWithoutInitialization(),
            PlayerManagerPlaybackServiceRestartPort.isTransportActiveWithoutInitialization()
        )
        assertEquals(
            player.isUsbExclusiveNativePlaybackStable(),
            PlayerManagerOutputSettingsObserversPort.isUsbExclusiveNativePlaybackStable()
        )
    }

    @Test
    fun `network monitor facade disarms an idle controller`() {
        PlaybackNetworkResumeOwner.disarm("test_idle")
        assertNull(PlaybackNetworkResumeOwner.pending())
    }

    @Test
    fun `heartbeat port keeps the persistence debounce and facade flow identity`() {
        val scheduled = mutableListOf<Long>()
        val persistence = player.statePersistence
        val previous = persistence.replaceScheduleForTest { _, _, debounce -> scheduled.add(debounce) }
        try {
            PlayerManagerPlaybackHeartbeatPort.scheduleStatePersist(STATE_PERSIST_DEBOUNCE_MS)
            assertEquals(listOf(STATE_PERSIST_DEBOUNCE_MS), scheduled)
            assertSame(player.heartbeat.heartbeatModeFlow, player.heartbeatModeFlow)
            assertSame(player.heartbeat.heartbeatRoomAutoOffFlow, player.heartbeatRoomAutoOffFlow)
            assertSame(player.heartbeat.heartbeatRoomRejectedFlow, player.heartbeatRoomRejectedFlow)
            assertSame(player.heartbeat.heartbeatCandidateExhaustedFlow, player.heartbeatCandidateExhaustedFlow)
        } finally {
            persistence.replaceScheduleForTest(previous)
        }
    }

    @Test
    fun `playback lifecycle port checks an initialized session with no player`() {
        val previousPlayer = player.engine.playerForTest
        val previousInitialized = player.initialized
        player.engine.installForTest(player = null, initialized = true)
        try {
            PlayerManagerPlaybackLifecyclePort.ensureInitialized()
            PlayerManagerPlaybackLifecyclePort.updateAudioOffloadPreferences("playback_port_test")
            assertTrue(PlayerManagerPlaybackLifecyclePort.prepareUsbExclusiveRouteForManualPlayback("playback_port_test"))
            assertTrue(player.initialized)
            assertFalse(player.isPlayerInitialized())
        } finally {
            player.engine.installForTest(player = previousPlayer, initialized = previousInitialized)
        }
    }

    @Test
    fun `command guard port preserves remote command and bypass decisions`() {
        val port = PlayerManagerPlaybackCommandGuardPort
        assertFalse(port.shouldBlockLocalRoomControl(PlaybackCommandSource.REMOTE_SYNC))
        assertFalse(port.shouldBlockLocalSongSwitch(song, PlaybackCommandSource.REMOTE_SYNC))
        var continued = false
        assertFalse(port.requestUsbExclusiveLoudPlaybackConfirmation(PlaybackCommandSource.LOCAL, true) {
            continued = true
        })
        assertFalse(continued)
    }

    @Test
    fun `song publication port invalidates the existing queue display revision`() {
        val revision = player.currentQueueDisplayRevisionFlow
        val previous = revision.value
        try {
            PlayerManagerPlaybackSongPublicationPort.bumpCurrentQueueDisplayRevision()
            assertSame(revision, player.currentQueueDisplayRevisionFlow)
            assertEquals(previous + 1, revision.value)
        } finally {
            player.nowPlaying.restoreQueueDisplayRevisionForTest(previous)
        }
    }

    @Test
    fun `song start transport port waits for the shared stream without replacing the queue`() {
        val queue = player.currentQueueFlow.value
        val previousSong = player.currentSongFlow.value
        val previousUrl = player.currentMediaUrlFlow.value
        val previousPosition = player.playbackPositionFlow.value
        val previousPlaying = player.isPlayingFlow.value
        val previousSeek = player.pendingSeekPositionOrNull()
        val previousAttempt = player.playbackAttempt.snapshotForTest()
        val previousEnvironment = PlayerDependencies.replaceForTest(null)
        player.nowPlaying.publishCurrentSong(null)
        player.currentMedia.publishMediaUrl("https://example.test/current")
        player.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 5_000L)
        try {
            PlayerTestEnvironment.install()
            PlayerManagerSongPlaybackStartTransportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
            assertNull(player.currentMediaUrlFlow.value)
            assertEquals(0L, player.playbackPositionFlow.value)
            assertSame(queue, player.currentQueueFlow.value)
        } finally {
            player.nowPlaying.publishCurrentSong(previousSong)
            player.currentMedia.publishMediaUrl(previousUrl)
            player.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
            player.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
            previousSeek?.let(player::rememberPendingSeekPosition)
            player.playbackAttempt.restoreForTest(previousAttempt)
            PlayerDependencies.replaceForTest(previousEnvironment)
        }
    }
}
