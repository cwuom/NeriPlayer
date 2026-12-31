package moe.ouom.neriplayer.core.player.playback.start

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.song
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.withFixture
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.youtube
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTarget
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 从点下一首歌到交给播放器：先后顺序不能乱，中途换了歌就不能再碰播放器 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SongPlaybackStartTest {

    @Test
    fun `a song is announced first and reaches the player after its address is known`() = withFixture {
        play(positionMs = 42_000L)
        assertTrue(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `a song opened paused is loaded but not started`() = withFixture {
        play(startPaused = true)
        assertFalse(didCall("ManagedPlaybackStart.startPlayerPlaybackWithFade"))
    }

    @Test
    fun `a seek made while the address was looked up wins`() = withFixture {
        url = { progress.rememberPendingSeekPosition(9_000L); SongUrlResult.Success("https://a", durationMs = 200_000L) }
        play(positionMs = 42_000L)
        assertTrue("ExoPlayer.seekTo(9000)" in calls)
    }

    @Test
    fun `the room keeps the quality label of the same song`() = withFixture {
        nowPlaying.publishCurrentSong(song(1L))
        currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless"))
        calls.clear()
        play(source = PlaybackCommandSource.REMOTE_SYNC)
        assertFalse("CurrentPlaybackMediaOwner.publishAudioInfo(null)" in calls.takeWhile { !it.startsWith("SongUrlResolver") })
    }

    @Test
    fun `the room drops the quality label of the song before`() = withFixture {
        nowPlaying.publishCurrentSong(song(2L))
        currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless"))
        calls.clear()
        play(source = PlaybackCommandSource.REMOTE_SYNC)
        assertTrue("CurrentPlaybackMediaOwner.publishAudioInfo(null)" in calls.takeWhile { !it.startsWith("SongUrlResolver") })
    }

    @Test
    fun `the exclusive USB output fades the old song out in its own time`() = withFixture {
        preferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) }
        answers["ExoPlayer.isPlaying"] = { true }
        start.playAtIndex(0, useTrackTransitionFade = true, forceStartupProtectionFade = true)
        scope.runCurrent()
        assertTrue(didCall("PlaybackVolumeOwner.fadeOutCurrentPlaybackIfNeeded"))
    }

    @Test
    fun `a YouTube song gets its cover and the next one is prepared`() = withFixture(youtube(1L), youtube(2L)) {
        play()
        assertTrue(didCall("YouTubePrefetchOwner.prefetchQueueWindow"))
    }

    @Test
    fun `behind the last YouTube song nothing is prepared`() = withFixture(youtube(1L)) {
        play()
        assertTrue(didCall("ExoPlayer.setMediaItem"))
        assertFalse(didCall("YouTubePrefetchOwner.prefetchQueueWindow"))
    }

    @Test
    fun `a Bilibili song looks up what to skip`() = biliVideo().let { video ->
        withFixture(video, song(2L)) {
            play()
            assertEquals(BiliVideoSkipTarget("BV1xx411c7mD", 7L), BiliVideoSkipPlaybackController.activeTargetFor(video))
        }
    }

    @Test
    fun `an address that comes too late is thrown away`() = withFixture {
        url = { attempt.advanceRequestToken(); SongUrlResult.Success("https://a") }
        play()
        assertFalse(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `a song changed during the fade is not loaded`() = withFixture {
        answers["PlaybackVolumeOwner.fadeOutCurrentPlaybackIfNeeded"] = { attempt.advanceRequestToken(); null }
        play()
        assertFalse(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `a song changed while the cache is checked is not loaded`() = withFixture {
        val synchronize = answers.getValue("PlaybackCacheDescriptors.synchronizeCachedPlaybackDescriptor")
        answers["PlaybackCacheDescriptors.synchronizeCachedPlaybackDescriptor"] = { attempt.advanceRequestToken(); synchronize(it) }
        play()
        assertFalse(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `nothing to play is reported once`() = withFixture {
        url = { SongUrlResult.Failure }
        play()
        assertEquals(1, callsTo("PlaybackFailureRecoveryOwner").size)
    }

    @Test
    fun `a music server gets another try before the song counts as failed`() = withFixture {
        url = { SongUrlResult.Failure }
        answers["ServerPlaybackRecovery.preserveServerPlaybackForRetry"] = { true }
        play()
        assertEquals(emptyList<String>(), callsTo("PlaybackFailureRecoveryOwner"))
    }

    @Test
    fun `a listener waits for the address the room shares`() = withFixture {
        url = { SongUrlResult.Failure }
        answers["ListenTogetherPlaybackGate.shouldAwaitSharedStreamFallback"] = { true }
        play()
        assertEquals(emptyList<String>(), callsTo("PlaybackFailureRecoveryOwner"))
    }

    @Test
    fun `a song that needs a login says so`() = withFixture {
        url = { SongUrlResult.RequiresLogin }
        play()
        assertEquals(1, callsTo("PlaybackFailureRecoveryOwner").size)
    }

    @Test
    fun `a listener does not have to log in when the room shares the address`() = withFixture {
        url = { SongUrlResult.RequiresLogin }
        answers["ListenTogetherPlaybackGate.shouldAwaitSharedStreamFallback"] = { true }
        play()
        assertEquals(emptyList<String>(), callsTo("PlaybackFailureRecoveryOwner"))
    }

    @Test
    fun `the player stops while the room decides what to play`() = withFixture {
        url = { SongUrlResult.WaitingForAuthoritativeStream }
        play()
        assertTrue(didCall("SongPlaybackStartTransportPort.stopCurrentPlaybackForListenTogetherAwaitingStream"))
    }

    @Test
    fun `a preview says that it is one`() = withFixture {
        url = { preview() }
        play()
        assertEquals(1, callsTo("PlayerEventChannels").size)
    }

    @Test
    fun `a preview gives way to the full song of the room`() = withFixture {
        url = { preview() }
        answers["ListenTogetherPlaybackGate.shouldAwaitSharedStreamFallback"] = { true }
        play()
        assertFalse(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `a song refused by a mod is skipped without an error`() = withFixture {
        mods = Mods(refusesSong = { it.id == 1L })
        play()
        assertEquals("PlaybackFailureRecoveryOwner.onRefused(1, LOCAL, false, null)", callsTo("PlaybackFailureRecoveryOwner").single())
    }

    @Test
    fun `stopping because a mod refused all songs that may play spends the skips behind them`() = withFixture(song(1L), song(2L), song(3L)) {
        val rule = dislikedSong(song(2L), count = 3)
        val list = DislikesFixture(rule, dislikedSong(song(3L)))
        list.installedDuring {
            mods = Mods(refusesSong = { true })
            play()
        }
        assertEquals("PlaybackFailureRecoveryOwner.onRefused(1, LOCAL, true, null)", callsTo("PlaybackFailureRecoveryOwner").single())
        assertEquals(listOf(setOf(rule.revision)), list.rejected)
    }

    @Test
    fun `a queue refused as a whole stops`() = withFixture(song(1L)) {
        mods = Mods(refusesSong = { true })
        play()
        assertEquals("PlaybackFailureRecoveryOwner.onRefused(1, LOCAL, true, null)", callsTo("PlaybackFailureRecoveryOwner").single())
    }

    @Test
    fun `mods are not asked while a room is active`() = withFixture {
        mods = Mods(refusesSong = { true })
        answers["ListenTogetherPlaybackGate.isActive"] = { true }
        play()
        assertTrue(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `other sources are only left for later when nobody else listens along`() {
        fun leavesThemForLater(switchesSource: Boolean, inRoom: Boolean): Boolean {
            var left = false
            withFixture {
                preferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = switchesSource) }
                answers["ListenTogetherPlaybackGate.isActive"] = { inRoom }
                val resolve = answers.getValue("SongUrlResolver.resolveSongUrl")
                answers["SongUrlResolver.resolveSongUrl"] = { left = it.getArgument(DEFERS_OTHER_SOURCES); resolve(it) }
                play()
            }
            return left
        }
        assertTrue(leavesThemForLater(switchesSource = true, inRoom = false))
        assertFalse(leavesThemForLater(switchesSource = true, inRoom = true))
        assertFalse(leavesThemForLater(switchesSource = false, inRoom = false))
    }

    @Test
    fun `a mod that skips a preview keeps the error to itself`() = withFixture {
        mods = Mods(limited = ModLimitAnswer.Skip)
        url = { preview() }
        play()
        assertEquals(emptyList<String>(), callsTo("PlayerEventChannels"))
    }

    @Test
    fun `a mod that stops at a preview still tells why`() = withFixture {
        mods = Mods(limited = ModLimitAnswer.Stop)
        url = { preview() }
        play()
        assertEquals(1, callsTo("PlayerEventChannels").size)
        assertFalse(didCall("ExoPlayer.setMediaItem"))
    }

    @Test
    fun `an error held back for a mod is shown when the mod does nothing`() = withFixture {
        mods = Mods(limited = null)
        answers["SongUrlResolver.resolveSongUrl"] = { call ->
            call.arguments.filterIsInstance<RefreshResolverSideEffects>().single().emitError { calls += "error shown" }
            call.arguments.filterIsInstance<SongUrlRetryBudget>().single().limit = PlaybackLimit(PlaybackLimit.Kind.Refused, "region")
            SongUrlResult.Failure
        }
        play()
        assertEquals(listOf("error shown"), calls.filter { it == "error shown" })
    }

    @Test
    fun `a cast song never reaches the local player`() = withFixture {
        answers["DlnaPlaybackBridge.tryInterceptPlayAtIndex"] = { call ->
            @Suppress("UNCHECKED_CAST") val admit = call.getArgument<suspend () -> Boolean>(4)
            scope.launch { calls += "cast=${admit()}" }
            true
        }
        play()
        assertTrue("cast=true" in calls)
        assertFalse(didCall("ExoPlayer.stop"))
    }

    @Test
    fun `a mod may refuse a cast song too`() = withFixture {
        mods = Mods(refusesSong = { true })
        answers["DlnaPlaybackBridge.tryInterceptPlayAtIndex"] = { call ->
            @Suppress("UNCHECKED_CAST") val admit = call.getArgument<suspend () -> Boolean>(4)
            scope.launch { calls += "cast=${admit()}" }
            true
        }
        play()
        assertTrue("cast=false" in calls)
        assertEquals(1, callsTo("PlaybackFailureRecoveryOwner").size)
    }

    @Test
    fun `too many failures in a row stop the queue`() = withFixture {
        repeat(10) { attempt.recordPlayFailure() }
        calls.clear()
        play()
        assertEquals(listOf("SongPlaybackStartTransportPort.stopPlaybackPreservingQueue(true)"), calls.toList())
    }

    @Test
    fun `a place outside the queue changes nothing`() = withFixture {
        play(index = 2)
        assertEquals(emptyList<String>(), calls.toList())
    }

    @Test
    fun `a second song replaces the first one before its address arrives`() = withFixture {
        start.playAtIndex(0)
        play(index = 1)
        assertEquals(1, calls.count { it.startsWith("ExoPlayer.setMediaItem") })
    }

    private fun biliVideo() = song(1L).copy(channelId = "bilibili", album = "Bilibili", audioId = "BV1xx411c7mD", subAudioId = "7")

    private fun preview() = SongUrlResult.Success("https://preview", isPreviewClip = true, noticeMessage = "30 seconds only")

    private class Mods(private val refusesSong: (SongItem) -> Boolean = { false }, private val limited: ModLimitAnswer? = null) : ModGate {
        override val asksBeforePlay = true
        override val asksBeforeDownload = false
        override val asksWhenLimited = true
        override suspend fun mayPlay(song: SongItem) = !refusesSong(song)
        override suspend fun mayDownload(song: SongItem) = true
        override fun downloaded(song: SongItem) = Unit
        override suspend fun limited(song: SongItem, limit: PlaybackLimit) = limited
    }

    private companion object {
        /** 它在 `SongUrlResolver.resolveSongUrl` 的参数里排第几 */
        const val DEFERS_OTHER_SOURCES = 6
    }
}
