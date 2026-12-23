package moe.ouom.neriplayer.core.player.audio.output

import android.app.Application
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.url.cache.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.core.player.url.resolve.FakeModAudio
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestSemantics
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbSinkRoutePort
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerManagerPlaybackQualityPortTest {
    @Test
    fun `local and raw server quality do not invoke any platform settings writer`() = runTest {
        // These sources have no writer in the platform map; reaching it would fail.
        PlayerManagerPlaybackQualityPort.persistPreferredQuality(PlaybackAudioSource.LOCAL, "hires")
        PlayerManagerPlaybackQualityPort.persistPreferredQuality(PlaybackAudioSource.SUBSONIC, "hires")
    }

    @Test
    fun `quality refresh does not resume a stopped USB sink with retained playback intent`() =
        withPlaybackState(playWhenReady = true, isPlaying = true, resumeRequested = true) { player ->
            assertTrue(PlayerManagerUsbSinkRoutePort.stopCurrentSink("usb_permission_granted", true))
            assertTrue(PlayerManager.resumePlaybackRequested)
            assertFalse(player.playWhenReady)
            assertFalse(player.isPlaying)

            val request = refreshRequest()

            assertFalse(request.resumePlaybackAfterRefresh)
            assertEquals(12_345L, request.resumePositionMs)
            assertEquals(12_345L, request.fallbackSeekPositionMs)
            assertTrue(PlayerManager.resumePlaybackRequested)
            verify(player, never()).play()

            assertTrue(PlayerManagerUsbSinkRoutePort.prepareSink(0, 12_345L, true, "usb_permission_granted"))
            assertTrue(player.playWhenReady)
            verify(player).play()
        }

    @Test
    fun `quality refresh preserves active playback`() =
        withPlaybackState(playWhenReady = true, isPlaying = true, resumeRequested = true) {
            assertTrue(refreshRequest().resumePlaybackAfterRefresh)
        }

    @Test
    fun `quality refresh preserves buffering playback requested by the player`() =
        withPlaybackState(playWhenReady = true, isPlaying = false, resumeRequested = true) {
            assertTrue(refreshRequest().resumePlaybackAfterRefresh)
        }

    @Test
    fun `quality refresh keeps user paused playback paused`() =
        withPlaybackState(playWhenReady = false, isPlaying = false, resumeRequested = false) {
            assertFalse(refreshRequest().resumePlaybackAfterRefresh)
        }

    @Test
    fun `quality refresh during an active cast re-casts instead of reloading the stopped local player`() =
        withPlaybackState(playWhenReady = false, isPlaying = false, resumeRequested = true) { player ->
            val previousRefresher = PlayerManagerPlaybackQualityPort.activeCastRefresher
            val recast = mutableListOf<SongItem>()
            try {
                PlayerManagerPlaybackQualityPort.activeCastRefresher = { song -> recast += song; true }
                PlayerManagerPlaybackQualityPort.refreshCurrentSong(PlaybackAudioSource.NETEASE, "quality_changed")

                assertEquals(listOf(450L), recast.map { it.id })
                assertNull(PlayerManager.urlRefresh.inFlightSemantics())
                verify(player, never()).play()
            } finally {
                PlayerManagerPlaybackQualityPort.activeCastRefresher = previousRefresher
            }
        }

    @Test
    fun `quality refresh for another source leaves the current song alone`() =
        withPlaybackState(playWhenReady = true, isPlaying = true, resumeRequested = true) {
            val previousRefresher = PlayerManagerPlaybackQualityPort.activeCastRefresher
            var recastCalls = 0
            try {
                PlayerManagerPlaybackQualityPort.activeCastRefresher = { recastCalls++; true }
                PlayerManagerPlaybackQualityPort.refreshCurrentSong(PlaybackAudioSource.BILIBILI, "quality_changed")

                assertEquals(0, recastCalls)
                assertNull(PlayerManager.urlRefresh.inFlightSemantics())
            } finally {
                PlayerManagerPlaybackQualityPort.activeCastRefresher = previousRefresher
            }
        }

    @Test
    fun `a mod song is fetched again only when it would be another file`() =
        withPlaybackState(playWhenReady = true, isPlaying = true, resumeRequested = true) {
            val manager = PlayerManager
            val mods = FakeModAudio()
            val repositories = mock(PlayerRepositoryDependencies::class.java)
            `when`(repositories.modAudio).thenReturn(mods)
            val previousEnvironment = PlayerDependencies.replaceForTest(null)
            val previousRefresher = PlayerManagerPlaybackQualityPort.activeCastRefresher
            val previousUrl = manager.currentMedia.mediaUrl.value
            val refreshed = mutableListOf<SongItem>()
            try {
                PlayerTestEnvironment.install(repositories = repositories)
                manager.playbackQualityOwner.rebindScope(manager.ioScope)
                PlayerManagerPlaybackQualityPort.activeCastRefresher = { refreshed += it; true }
                val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef("com.example.demo", "1").mediaUri)
                manager.nowPlaying.publishCurrentSong(song)
                manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.MOD))
                manager.currentMedia.publishMediaUrl(OFFLINE_CACHE_URL_PREFIX + manager.computeCacheKey(song))

                PlayerManagerPlaybackQualityPort.refreshCurrentSong(PlaybackAudioSource.MOD, "quality_changed")
                assertTrue("the same level gives the same file", refreshed.isEmpty())

                PlayerManagerPlaybackQualityPort.persistPreferredQuality(PlaybackAudioSource.MOD, "mod:Master")
                yield()
                assertEquals("mod:Master", mods.picked)
                assertEquals(listOf(song), refreshed)
            } finally {
                manager.currentMedia.publishMediaUrl(previousUrl)
                PlayerManagerPlaybackQualityPort.activeCastRefresher = previousRefresher
                PlayerDependencies.replaceForTest(previousEnvironment)
            }
        }

    private suspend fun refreshRequest(): RefreshRequestSemantics {
        PlayerManagerPlaybackQualityPort.refreshCurrentSong(PlaybackAudioSource.NETEASE, "quality_changed")
        return requireNotNull(PlayerManager.urlRefresh.inFlightSemantics())
    }

    private fun withPlaybackState(
        playWhenReady: Boolean,
        isPlaying: Boolean,
        resumeRequested: Boolean,
        check: suspend (ExoPlayer) -> Unit
    ) = runTest {
        val manager = PlayerManager
        val previousPlayer = PlayerManager.engine.playerForTest
        val previousApplication = PlayerManager.engine.applicationForTest
        val previousIoScope = manager.ioScope
        val previousSong = manager.currentSongFlow.value
        val previousAudioInfo = manager.currentMedia.audioInfo.value
        val previousResumeRequested = manager.resumePlaybackRequested
        val previousRefreshKey = manager.urlRefresh.lastRefreshKey
        val previousRefreshAtMs = manager.urlRefresh.lastRefreshAtMs
        val previousMuteVolume = manager.playbackVolume.audioRouteMuteRestoreVolume
        val previousExplicitMuteRestore = manager.playbackVolume.audioRouteMuteRequiresExplicitRestore
        val previousMuteSuppressed = manager.audioRouteMuteSuppressedFlow.value
        val player = mock(ExoPlayer::class.java)
        var actualPlayWhenReady = playWhenReady
        var actualIsPlaying = isPlaying
        `when`(player.currentPosition).thenReturn(12_345L)
        `when`(player.playWhenReady).thenAnswer { actualPlayWhenReady }
        `when`(player.isPlaying).thenAnswer { actualIsPlaying }
        doAnswer { invocation ->
            actualPlayWhenReady = invocation.getArgument(0)
            null
        }.`when`(player).playWhenReady = anyBoolean()
        doAnswer {
            actualIsPlaying = false
            null
        }.`when`(player).stop()

        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            manager.engine.installForTest(player = player, application = mock(Application::class.java))
            // 只检查真实 Port 创建的刷新请求，解析任务留在调度器中并在结束时取消
            manager.runtimeSession.installForTest(ioScope = backgroundScope)
            manager.nowPlaying.publishCurrentSong(SongItem(
                id = 450L,
                name = "Quality refresh",
                artist = "Test artist",
                album = "Test album",
                albumId = 0L,
                durationMs = 60_000L,
                coverUrl = null
            ))
            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.NETEASE))
            manager.playbackResume.updateResumeRequested(resumeRequested)
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = null)
            manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = false)
            check(player)
        } finally {
            manager.urlRefresh.cancelInFlight()
            manager.runtimeSession.installForTest(ioScope = previousIoScope)
            manager.playbackQualityOwner.rebindScope(previousIoScope)
            manager.nowPlaying.publishCurrentSong(previousSong)
            manager.currentMedia.publishAudioInfo(previousAudioInfo)
            manager.playbackResume.updateResumeRequested(previousResumeRequested)
            manager.urlRefresh.restoreCooldownForTest(previousRefreshKey, previousRefreshAtMs)
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = previousMuteVolume)
            manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = previousExplicitMuteRestore)
            manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = previousMuteSuppressed)
            PlayerManager.engine.installForTest(player = previousPlayer, application = previousApplication)
            Dispatchers.resetMain()
        }
    }
}
