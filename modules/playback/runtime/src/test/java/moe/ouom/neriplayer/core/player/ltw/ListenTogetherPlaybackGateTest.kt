package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.data.ltw.playback.LISTEN_TOGETHER_LISTENER_SAFETY_RESUME_CAUSE
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomSettings
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherPlaybackGateTest {
    private val port = FakeGatePort()
    private val gate = ListenTogetherPlaybackGate(port)

    @Test
    fun `lan session counts as active and its host is the controller`() {
        port.lanActive = true
        assertTrue(gate.isActive())
        assertFalse(gate.isCurrentUserController())
        assertTrue(gate.shouldMuteListenerForAudioRouteLoss())

        port.lanHost = true
        assertTrue(gate.isCurrentUserController())
        assertFalse(gate.shouldMuteListenerForAudioRouteLoss())
    }

    @Test
    fun `room role decides control and audio route muting`() {
        assertFalse(gate.shouldMuteListenerForAudioRouteLoss())

        joinAsListener()
        assertTrue(gate.isActive())
        assertFalse(gate.isCurrentUserController())
        assertTrue(gate.shouldMuteListenerForAudioRouteLoss())

        joinAsController()
        assertTrue(gate.isCurrentUserController())
        assertFalse(gate.shouldMuteListenerForAudioRouteLoss())
    }

    @Test
    fun `safety pause holds playback until the resume completes`() {
        joinAsListener()
        assertFalse(gate.shouldHoldPlaybackForSafetyPause(causeType = "remote_play"))

        gate.markSafetyPausePendingResume()
        assertTrue(gate.shouldHoldPlaybackForSafetyPause(causeType = "remote_play"))
        assertFalse(gate.shouldHoldPlaybackForSafetyPause(LISTEN_TOGETHER_LISTENER_SAFETY_RESUME_CAUSE))

        assertTrue(gate.requestSafetyPauseResume())
        gate.completeSafetyPauseResume()
        assertFalse(gate.shouldHoldPlaybackForSafetyPause(causeType = "remote_play"))
    }

    @Test
    fun `a resume started before a newer safety pause cannot clear it`() {
        joinAsListener()
        gate.markSafetyPausePendingResume()
        assertTrue(gate.requestSafetyPauseResume())
        assertTrue(gate.isSafetyPauseResumeInFlight())

        gate.markSafetyPausePendingResume()
        assertFalse(gate.isSafetyPauseResumeInFlight())
        gate.completeSafetyPauseResume()

        assertTrue(gate.shouldHoldPlaybackForSafetyPause(causeType = "remote_play"))
        assertTrue(gate.requestSafetyPauseResume())
        assertEquals(2, port.listenTogether.resumeRequests)
    }

    @Test
    fun `safety pause resume is requested once until retried or cleared`() {
        joinAsListener()
        assertFalse(gate.requestSafetyPauseResume())

        gate.markSafetyPausePendingResume()
        assertTrue(gate.requestSafetyPauseResume())
        assertTrue(gate.requestSafetyPauseResume())
        assertEquals(1, port.listenTogether.resumeRequests)

        gate.retrySafetyPauseResume()
        assertTrue(gate.requestSafetyPauseResume())
        assertEquals(2, port.listenTogether.resumeRequests)

        joinAsController()
        assertFalse(gate.requestSafetyPauseResume())
        joinAsListener()
        assertFalse(gate.requestSafetyPauseResume())
        assertEquals(2, port.listenTogether.resumeRequests)

        gate.markSafetyPausePendingResume()
        gate.clearSafetyPause()
        assertFalse(gate.requestSafetyPauseResume())
    }

    @Test
    fun `listeners await the shared stream only while the controller link is missing`() {
        val song = neteaseSong(42)
        assertNull(gate.targetStableKey())
        assertFalse(gate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = true))

        joinAsListener()
        assertEquals("netease:42", gate.targetStableKey())
        assertTrue(gate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = true))
        assertFalse(gate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = false))

        joinAsListener(room(track = neteaseTrack(42, streamUrl = TRUSTED_STREAM_URL)))
        assertFalse(gate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = true))
        assertFalse(gate.shouldWaitForAuthoritativeStream(song))

        joinAsListener()
        port.listenTogether.unavailableAudioLinks += ROOM_ID to "netease:42"
        assertTrue(gate.isAuthoritativeStreamConfirmedUnavailable(song))
        assertFalse(gate.shouldAwaitSharedStreamFallback(song, localResolutionRequiresSharedStream = true))
    }

    @Test
    fun `local resolution is pending only for the loading current song`() {
        val song = neteaseSong(42)
        port.currentSong = song
        assertFalse(gate.isLocalResolutionPendingFor(song))

        port.pendingMediaLoad = true
        assertFalse(gate.isLocalResolutionPendingFor(song))

        port.playJobActive = true
        assertTrue(gate.isLocalResolutionPendingFor(song))
        assertFalse(gate.isLocalResolutionPendingFor(neteaseSong(43)))
        assertFalse(gate.isLocalResolutionPendingFor(unresolvedYouTubeSong()))
    }

    @Test
    fun `stable key needs both a channel and an audio id`() {
        assertEquals("netease:42", neteaseSong(42).listenTogetherStableKeyOrNull())
        assertNull(unresolvedYouTubeSong().listenTogetherStableKeyOrNull())
    }

    private fun joinAsListener(room: ListenTogetherRoomState? = room()) {
        port.listenTogether.sessionState.value = ListenTogetherSessionState(
            roomId = ROOM_ID,
            userUuid = LISTENER_UUID,
            role = "listener"
        )
        port.listenTogether.roomState.value = room
    }

    private fun joinAsController() {
        port.listenTogether.sessionState.value = ListenTogetherSessionState(
            roomId = ROOM_ID,
            userUuid = CONTROLLER_UUID,
            role = "controller"
        )
        port.listenTogether.roomState.value = room()
    }

    private fun room(track: ListenTogetherTrack? = neteaseTrack(42)) = ListenTogetherRoomState(
        roomId = ROOM_ID,
        version = 1L,
        controllerUserUuid = CONTROLLER_UUID,
        settings = ListenTogetherRoomSettings(shareAudioLinks = true),
        track = track,
        roomStatus = ListenTogetherRoomStatuses.ACTIVE
    )

    private fun neteaseTrack(id: Long, streamUrl: String? = null) = ListenTogetherTrack(
        stableKey = "netease:$id",
        channelId = ListenTogetherChannels.NETEASE,
        audioId = id.toString(),
        streamUrl = streamUrl,
        name = "Song $id",
        artist = "Artist"
    )

    private fun neteaseSong(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = ListenTogetherChannels.NETEASE,
        audioId = id.toString()
    )

    private fun unresolvedYouTubeSong() = SongItem(
        id = 7L,
        name = "Video",
        artist = "Artist",
        album = "YouTube Music",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = ListenTogetherChannels.YOUTUBE_MUSIC
    )

    private class FakeGatePort : ListenTogetherPlaybackGatePort {
        override val listenTogether = FakeListenTogetherAccess()
        var lanActive = false
        var lanHost = false
        var pendingMediaLoad = false
        var playJobActive = false
        var currentSong: SongItem? = null

        override fun isLanSessionActive(): Boolean = lanActive
        override fun isLanHost(): Boolean = lanHost
        override fun isPendingMediaLoadActive(): Boolean = pendingMediaLoad
        override fun isPlayJobActive(): Boolean = playJobActive
        override fun currentSong(): SongItem? = currentSong
    }

    private companion object {
        const val ROOM_ID = "room-1"
        const val CONTROLLER_UUID = "controller-uuid"
        const val LISTENER_UUID = "listener-uuid"
        const val TRUSTED_STREAM_URL = "https://m801.music.126.net/20260101/song-42.flac"
    }
}
