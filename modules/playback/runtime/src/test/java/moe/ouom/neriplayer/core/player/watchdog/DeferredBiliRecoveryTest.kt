package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.url.refresh.UrlRefreshOperation
import android.app.Application
import androidx.media3.common.MediaItem
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DeferredBiliRecoveryTest {
    private val manager = PlayerManager
    private val primary = SongUrlResult.Success(
        url = "https://audio.example/primary",
        candidateUrls = listOf("https://audio.example/backup"),
        cacheKeyOverride = "bili-auto-main",
        deferredNeteaseAutoBiliCandidateId = "main-video"
    )
    private val song = SongItem(
        id = 518L, name = "Song", artist = "Artist", album = "Album",
        albumId = 42L, durationMs = 180_000L, coverUrl = null
    )

    @Test
    fun `first recovery selects the backup CDN without starting a search`() = withPlayer {
        assertTrue(recover())
        assertEquals(primary.candidateUrls.single(), manager.playbackAttempt.currentCandidate()?.url)
        assertEquals(12_000L, manager.playbackAttempt.resumePositionMs)
        assertNull(manager.urlRefresh.inFlightSemantics())
    }

    @Test
    fun `one search handles repeated failures and a late result cannot replace another song`() = withPlayer { player ->
        manager.playbackAttempt.overrideForTest { copy(activeUrlIndex = 1) }
        val searched = mutableListOf<String>()
        withLateSearch(searched) {
            manager.nowPlaying.publishCurrentSong(song.copy(id = 519L))
            manager.playbackAttempt.advanceRequestToken()
        }.use {
            assertTrue(recover())
            val first = requireNotNull(manager.urlRefresh.inFlightSemantics())
            assertEquals("main-video", first.failedNeteaseAutoBiliCandidateId)
            assertTrue(recover("startup_stall"))
            assertSame(first, manager.urlRefresh.inFlightSemantics())
            runCurrent()
        }
        assertEquals(listOf("main-video"), searched)
        assertEquals(primary.candidateUrls.single(), manager.playbackAttempt.currentCandidate()?.url)
        assertTrue(player.commands.isEmpty())
    }

    @Test
    fun `a newer refresh on the same playback request owns the result`() = withPlayer { player ->
        manager.playbackAttempt.overrideForTest { copy(activeUrlIndex = 1) }
        val searched = mutableListOf<String>()
        withLateSearch(searched) {
            val previous = requireNotNull(manager.urlRefresh.inFlightSemantics())
            manager.urlRefresh.startOrReuse(
                semantics = previous.copy(reason = "replacement", failedNeteaseAutoBiliCandidateId = null),
                start = { UrlRefreshOperation(CompletableDeferred(), Job()) }
            )
        }.use {
            assertTrue(recover())
            runCurrent()
        }
        assertEquals(listOf("main-video"), searched)
        assertEquals("replacement", manager.urlRefresh.inFlightSemantics()?.reason)
        assertEquals(primary.candidateUrls.single(), manager.playbackAttempt.currentCandidate()?.url)
        assertTrue(player.commands.isEmpty())
    }

    @Test
    fun `an alternate video installs and resumes at the latest position`() = withPlayer { player ->
        val searched = mutableListOf<String>()
        manager.playbackAttempt.overrideForTest { copy(activeUrlIndex = 1) }
        manager.playbackAttempt.overrideForTest { copy(loadedMediaRequestToken = requestToken) }
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 15_000L)
        player.positionMs = 0L
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            // 播放持久化属于独立的数据库测试，避免替换曲目时产生磁盘写入
            val persistence = Class.forName("moe.ouom.neriplayer.core.player.persistence.PlayerManagerStatePersistenceExtensionsKt")
            mockStatic(persistence) { call ->
                if (call.method.name == "persistStateImpl") Unit else call.callRealMethod()
            }.use {
                withLateSearch(searched) {
                    manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 18_000L)
                }.use {
                    assertTrue(recover("startup_stall"))
                    val semantics = requireNotNull(manager.urlRefresh.inFlightSemantics())
                    assertEquals(15_000L, semantics.resumePositionMs)
                    val active = manager.urlRefresh.startOrReuse(
                        semantics, start = { error("missing refresh") }
                    )
                    active.operation.job.join()
                }
            }
            val installed = ArgumentCaptor.forClass(MediaItem::class.java)
            verify(player.player).setMediaItem(installed.capture())
            assertEquals("https://audio.example/late-match", installed.value.localConfiguration?.uri.toString())
            assertEquals(listOf("main-video"), searched)
            assertEquals(18_000L, player.positionMs)
            assertTrue(player.commands.containsAll(listOf("seekTo(18000)", "prepare", "play")))
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun recover(reason: String = "player_error") =
        manager.playbackCandidates.trySwitchToNext(reason, invalidateCurrentCache = false)

    private fun withLateSearch(searched: MutableList<String>, beforeResult: () -> Unit): AutoCloseable {
        // 在搜索返回前模拟外部播放事件，保留真实的刷新所有权及结果安装流程
        val resolver = Class.forName("moe.ouom.neriplayer.core.player.resolver.netease.PlayerManagerNeteaseAutoSourceSwitchKt")
        return mockStatic(resolver) { call ->
            if (call.method.name == "selectNeteaseBiliSources") {
                searched += call.getArgument<String>(2)
                beforeResult()
                SongUrlResult.Success(url = "https://audio.example/late-match")
            } else {
                call.callRealMethod()
            }
        }
    }

    private fun withPlayer(block: suspend TestScope.(FakeExoPlayer) -> Unit) {
        val previousMain = manager.mainScope
        val previousIo = manager.ioScope
        val previousSong = manager.currentSongFlow.value
        val previousResume = manager.resumePlaybackRequested
        val previousAttempt = manager.playbackAttempt.snapshotForTest()
        val previousRefreshKey = manager.urlRefresh.lastRefreshKey
        val previousRefreshTime = manager.urlRefresh.lastRefreshAtMs
        val previousAutoSourceSwitch = manager.playerPreferences.quality.neteaseAutoSourceSwitchEnabled
        val previousInitialized = manager.initialized
        val previousUrl = manager.currentMedia.mediaUrl.value
        val previousUrlTime = manager.currentMedia.resolvedAtMs
        val previousAudio = manager.currentMedia.audioInfo.value
        val previousPositionFlow = manager.playbackPositionFlow.value
        val previousOffload = manager.lastRequiresPcmAudioProcessing
        val previousTransport = manager.playbackTransportOwner
        val previousFade = manager.playbackVolume.volumeFadeJobForTest
        val previousSeek = manager.pendingSeekPositionOrNull()
        val previousExpedited = manager.expeditedYouTubeSeekRecoveryPending
        check(manager.urlRefresh.inFlightSemantics() == null)
        PlayerTestEnvironment.install()
        val fake = FakeExoPlayer().apply { positionMs = 12_000L }
        fake.installInto(manager, ApplicationProvider.getApplicationContext<Application>()) {
            runTest {
                try {
                    manager.runtimeSession.installForTest(mainScope = backgroundScope)
                    manager.runtimeSession.installForTest(ioScope = backgroundScope)
                    manager.nowPlaying.publishCurrentSong(song)
                    manager.playbackResume.updateResumeRequested(true)
                    manager.playbackAttempt.overrideForTest {
                        copy(
                            candidates = primary.playbackCandidates(),
                            activeUrlIndex = 0,
                            commandSource = PlaybackCommandSource.LOCAL
                        )
                    }
                    manager.engine.installForTest(initialized = false)
                    manager.playerPreferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = true) }
                    manager.runtimeSession.installForTest(playbackTransportOwner = mock(PlaybackTransportOwner::class.java))
                    manager.playbackVolume.volumeFadeJobForTest = null
                    manager.clearPendingSeekPosition()
                    block(fake)
                } finally {
                    manager.urlRefresh.cancelInFlight()
                    backgroundScope.coroutineContext.cancelChildren()
                    manager.runtimeSession.installForTest(mainScope = previousMain)
                    manager.runtimeSession.installForTest(ioScope = previousIo)
                    manager.nowPlaying.publishCurrentSong(previousSong)
                    manager.playbackResume.updateResumeRequested(previousResume)
                    manager.urlRefresh.restoreCooldownForTest(previousRefreshKey, previousRefreshTime)
                    manager.engine.installForTest(initialized = previousInitialized)
                    manager.playerPreferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = previousAutoSourceSwitch) }
                    manager.currentMedia.publishMediaUrl(previousUrl)
                    manager.currentMedia.markResolvedAt(previousUrlTime)
                    manager.currentMedia.publishAudioInfo(previousAudio)
                    manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPositionFlow)
                    manager.playbackAttempt.overrideForTest {
                        copy(
                            requestToken = previousAttempt.requestToken,
                            candidates = previousAttempt.candidates,
                            activeUrlIndex = previousAttempt.activeUrlIndex,
                            resumePositionMs = previousAttempt.resumePositionMs,
                            commandSource = previousAttempt.commandSource,
                            loadedMediaRequestToken = previousAttempt.loadedMediaRequestToken,
                            pendingMediaLoadActive = previousAttempt.pendingMediaLoadActive,
                            progressAdvanceReported = previousAttempt.progressAdvanceReported,
                            progressBaselinePositionMs = previousAttempt.progressBaselinePositionMs,
                            lastHandledTrackEndKey = previousAttempt.lastHandledTrackEndKey,
                            lastTrackEndHandledAtMs = previousAttempt.lastTrackEndHandledAtMs
                        )
                    }
                    manager.engine.installForTest(lastRequiresPcmAudioProcessing = previousOffload)
                    manager.runtimeSession.installForTest(playbackTransportOwner = previousTransport)
                    manager.playbackVolume.volumeFadeJobForTest = previousFade
                    manager.clearPendingSeekPosition()
                    previousSeek?.let(manager::rememberPendingSeekPosition)
                    manager.playbackProgressOwner.setExpeditedYouTubeSeekRecoveryPending(previousExpedited)
                    PlayerTestEnvironment.reset()
                }
            }
        }
    }
}
