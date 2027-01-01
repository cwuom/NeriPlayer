package moe.ouom.neriplayer.core.player.runtime.progress


import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackProgressOwnerTest {
    @Test
    fun `long form progress follows song identity and periodic persistence window`() {
        var now = 0L
        val first = song(1L, 1_800_000L)
        val port = RecordingPort().apply {
            current = first
            reportedPosition = 80_000L
            remembered = 70_000L
        }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { now }
        owner.onCurrentSongPublished(first)

        assertEquals(70_000L, owner.resolveRememberedStartPosition(first, 0L, true))
        owner.persistPreviousSongProgress(first, first.copy(name = "renamed"))
        assertTrue(port.persisted.isEmpty())

        owner.persistPreviousSongProgress(first, song(2L, 1_800_000L))
        assertEquals(listOf(first.id to 80_000L), port.persisted)
        now = 15_000L
        owner.persistPeriodicLongFormProgress(90_000L, 15_000L)
        owner.persistPeriodicLongFormProgress(91_000L, 15_000L)
        assertEquals(listOf(first.id to 80_000L), port.persisted)
        assertEquals(listOf(first.id to 90_000L), port.checkpoints)
    }

    @Test
    fun `playing ticks only checkpoint while pause and track change still save in full`() {
        var now = 0L
        val first = song(1L, 1_800_000L)
        val port = RecordingPort().apply { current = first }
        val owner = PlaybackProgressOwner(port, { a, b -> a.id == b?.id }) { now }
        repeat(3) { round ->
            now += 15_000L
            owner.persistPeriodicLongFormProgress(60_000L + now, 15_000L)
            assertEquals(round + 1, port.checkpoints.size)
        }
        assertTrue(port.persisted.isEmpty())

        owner.persistLongFormProgress(first, 106_000L, 0L)
        port.reportedPosition = 107_000L
        owner.persistPreviousSongProgress(first, song(2L, 1_800_000L))

        assertEquals(listOf(106_000L, 107_000L), port.persisted.map { it.second })
        assertEquals(3, port.checkpoints.size)
    }

    @Test
    fun `a station joins the live sound instead of an old position`() {
        val station = ServerRadioRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "a").toSong("Night", "night.test", null)
        val owner = PlaybackProgressOwner(RecordingPort(), { first, second -> first.id == second?.id }) { 0L }
        assertEquals(0L, owner.resolveRememberedStartPosition(station, 24_000L, true))
        assertEquals(24_000L, owner.resolveRememberedStartPosition(song(1L, 200_000L), 24_000L, false))
    }

    @Test
    fun `duration backfill updates unknown queue and current song once`() {
        val current = song(1L, 0L)
        val port = RecordingPort().apply {
            this.current = current
            playerDuration = 1_200_000L
        }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }

        owner.maybeBackfillCurrentSongDurationFromPlayer()

        assertEquals(1_200_000L, owner.duration.value)
        assertEquals(1_200_000L, port.current?.durationMs)
        assertEquals(1, port.queueUpdates)
        assertEquals(1, port.immediatePersists)
    }

    @Test
    fun `pending seek masks transient player position and clears on arrival`() {
        val owner = PlaybackProgressOwner(RecordingPort(), { first, second -> first.id == second?.id }) { 0L }
        owner.rememberPendingSeekPosition(60_000L)
        owner.setExpeditedYouTubeSeekRecoveryPending(true)

        assertEquals(60_000L, owner.resolveDisplayedPosition(1_000L))
        assertEquals(60_100L, owner.resolveDisplayedPosition(60_100L))
        assertNull(owner.pendingSeekPositionOrNull())
        assertFalse(owner.expeditedYouTubeSeekRecoveryPending)
    }

    @Test
    fun `pending media load exposes requested position before seek confirmation`() {
        val port = RecordingPort().apply {
            pendingLoad = true
            pendingLoadPosition = 42_000L
        }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.rememberPendingSeekPosition(60_000L)

        assertEquals(42_000L, owner.resolveDisplayedPosition(0L))
        assertEquals(60_000L, owner.pendingSeekPositionOrNull())
    }

    @Test
    fun `progress stats clock starts immediately and throttles subsequent ticks`() {
        var now = 1_000L
        val owner = PlaybackProgressOwner(RecordingPort(), { first, second -> first.id == second?.id }) { now }

        assertTrue(owner.shouldRecordStats(5_000L))
        now += 4_999L
        assertFalse(owner.shouldRecordStats(5_000L))
        now += 1L
        assertTrue(owner.shouldRecordStats(5_000L))
        owner.resetStatsClock()
        assertTrue(owner.shouldRecordStats(5_000L))
    }

    @Test
    fun `pause duration and short local flush use known positive duration`() {
        val owner = PlaybackProgressOwner(RecordingPort(), { first, second -> first.id == second?.id }) { 0L }
        assertEquals(5_000L, owner.resolveExpectedPauseDuration(5_000L, 10_000L))
        assertEquals(10_000L, owner.resolveExpectedPauseDuration(0L, 10_000L))
        assertEquals(10_000L, owner.resolveExpectedPauseDuration(null, 10_000L))
        assertTrue(owner.shouldFlushShortLocalSong(1L))
        assertTrue(owner.shouldFlushShortLocalSong(5_000L))
        assertFalse(owner.shouldFlushShortLocalSong(0L))
        assertFalse(owner.shouldFlushShortLocalSong(5_001L))
    }

    @Test
    fun `duration reconciliation skips invalid and unrelated songs`() {
        val first = song(1L, 0L)
        val port = RecordingPort().apply { current = first; queuedChanged = false }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.maybeUpdateSongDuration(first, 0L)
        assertEquals(0, port.queueUpdates)
        owner.maybeUpdateSongDuration(song(2L, 0L), 90_000L)
        assertEquals(0L, owner.duration.value)
        assertEquals(0, port.immediatePersists)
        owner.maybeUpdateSongDuration(first, 90_000L)
        assertEquals(90_000L, owner.duration.value)
        assertEquals(90_000L, port.current?.durationMs)
        assertEquals(1, port.immediatePersists)
        owner.maybeUpdateSongDuration(first, 100_000L)
        assertEquals(100_000L, owner.duration.value)
        assertEquals(1, port.immediatePersists)
    }

    @Test
    fun `backfill and current progress honor missing player and long form preference`() {
        val first = song(1L, 1_800_000L)
        val port = RecordingPort()
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 20_000L }
        owner.maybeBackfillCurrentSongDurationFromPlayer()
        owner.persistCurrentLongFormProgress()
        assertTrue(port.persisted.isEmpty())
        port.current = first
        owner.maybeBackfillCurrentSongDurationFromPlayer()
        assertEquals(0, port.queueUpdates)
        port.playerDuration = 1_900_000L
        owner.maybeBackfillCurrentSongDurationFromPlayer()
        assertEquals(1_900_000L, owner.duration.value)
        port.reportedPosition = 50_000L
        owner.persistCurrentLongFormProgress()
        assertEquals(listOf(first.id to 50_000L), port.persisted)
        port.rememberEnabled = false
        owner.persistCurrentLongFormProgress()
        assertEquals(1, port.persisted.size)
        assertEquals(4_000L, owner.resolveRememberedStartPosition(first, 4_000L, false))
        assertEquals(4_000L, owner.resolveRememberedStartPosition(first, 4_000L, true))
    }

    @Test
    fun `periodic long form persistence skips short song and disabled preference`() {
        var now = 10_000L
        val port = RecordingPort().apply { current = song(1L, 30_000L) }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { now }
        owner.persistPeriodicLongFormProgress(10_000L, 5_000L)
        assertTrue(port.checkpoints.isEmpty())
        port.current = song(2L, 1_800_000L)
        port.rememberEnabled = false
        owner.persistPeriodicLongFormProgress(10_000L, 5_000L)
        assertTrue(port.checkpoints.isEmpty())
        port.rememberEnabled = true
        owner.persistPeriodicLongFormProgress(10_000L, 5_000L)
        assertEquals(1, port.checkpoints.size)
        now += 4_999L
        owner.persistPeriodicLongFormProgress(11_000L, 5_000L)
        assertEquals(1, port.checkpoints.size)
        assertTrue(port.persisted.isEmpty())
    }

    @Test
    fun `unknown duration keeps a saved podcast breakpoint instead of overwriting it`() {
        val port = RecordingPort().apply { current = podcastSong(1L, 0L) }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }

        owner.persistLongFormProgress(port.current, 30_000L, 0L)
        owner.persistPeriodicLongFormProgress(30_000L, 0L)

        assertTrue(port.persisted.isEmpty())
        assertTrue(port.checkpoints.isEmpty())
    }

    @Test
    fun `a short episode is remembered and continues, and says so once`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 15_000L }
        owner.persistPeriodicLongFormProgress(120_000L, 15_000L)
        assertEquals(listOf(1L to 120_000L), port.checkpoints)

        port.remembered = 120_000L
        assertEquals(120_000L, owner.startPosition(episode, 0L, true))
        val resumed = requireNotNull(owner.resumed.value)
        assertEquals(episode, resumed.song)
        assertEquals(120_000L, resumed.positionMs)
        assertTrue(resumed.announceOnce())
        assertFalse(resumed.announceOnce())
    }

    @Test
    fun `only a start from the remembered place counts as continuing`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { remembered = 120_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        fun continues(requestedMs: Long = 0L, allow: Boolean = true, song: SongItem = episode): Boolean {
            owner.onResumed(episode, 1L)
            owner.startPosition(song, requestedMs, allow)
            return owner.resumed.value != null
        }
        assertTrue(continues())
        assertFalse("the listener picked the place", continues(requestedMs = 60_000L))
        assertFalse("the next round of a repeat", continues(allow = false))
        assertFalse("too short for a song", continues(song = song(2L, 300_000L)))
        port.rememberEnabled = false
        assertFalse("turned off", continues())
        port.rememberEnabled = true
        port.remembered = 0L
        assertFalse("never heard before", continues())
    }

    @Test
    fun `playing the episode that is already on does not jump back to the last saved place`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode; reportedPosition = 131_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.setDuration(300_000L)
        owner.persistBeforePlaying(podcastSong(2L, 300_000L))
        assertEquals("another one is saved when the song changes", emptyList<Pair<Long, Long>>(), port.persisted)
        owner.persistBeforePlaying(episode)
        port.reportedPosition = 2_000L
        owner.persistBeforePlaying(episode)
        assertEquals("the first seconds are not worth keeping", listOf(1L to 131_000L), port.persisted)
        port.reportedPosition = 299_000L
        owner.persistBeforePlaying(episode)
        assertEquals("tapped at the end it starts over", 1L to 0L, port.persisted.last())
    }

    @Test
    fun `a place restored with the queue does not replace a newer one from another device`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode; reportedPosition = 40_000L; remembered = 120_000L; playerHasSong = false }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.setDuration(300_000L)
        owner.persistBeforePlaying(episode)
        assertEquals(emptyList<Pair<Long, Long>>(), port.persisted)
        assertEquals(120_000L, owner.startPosition(episode, 0L, true))

        port.casting = true
        owner.persistBeforePlaying(episode)
        assertEquals("a place reported by the television is a real one", 40_000L, owner.startPosition(episode, 0L, true))
    }

    @Test
    fun `the place just saved counts even before the history has it`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode; reportedPosition = 131_000L; remembered = 120_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.setDuration(300_000L)
        owner.persistBeforePlaying(episode)
        assertEquals(131_000L, owner.startPosition(episode, 0L, true))
        assertEquals(131_000L, owner.resumed.value?.positionMs)
        assertEquals("only for the start it was saved for", 120_000L, owner.startPosition(episode, 0L, true))

        port.reportedPosition = 299_000L
        owner.persistBeforePlaying(episode)
        assertEquals("tapped at the end it starts over", 0L, owner.startPosition(episode, 0L, true))
    }

    @Test
    fun `a saved place that was not used does not outlive later ones`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode; reportedPosition = 131_000L; remembered = 200_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 60_000L }
        owner.setDuration(300_000L)
        val later = listOf<() -> Unit>(
            { owner.persistPeriodicLongFormProgress(200_000L, 0L) },
            { owner.persistLongFormProgress(episode, 200_000L, 300_000L) },
            { owner.persistSeekPosition(episode, 200_000L, 300_000L, byListener = true) },
            { owner.persistBeforePlaying(podcastSong(2L, 300_000L)) }
        )
        for (change in later) {
            owner.persistBeforePlaying(episode)
            change()
            assertEquals(200_000L, owner.startPosition(episode, 0L, true))
        }
        owner.persistBeforePlaying(episode)
        assertEquals("another episode has its own place", 200_000L, owner.startPosition(podcastSong(2L, 300_000L), 0L, true))
    }

    @Test
    fun `where the last song was does not count for the next one`() {
        val next = podcastSong(2L, 300_000L)
        // 开着随机播放时，新的一期先成为当前歌曲，位置还是上一首的
        val port = RecordingPort().apply { remembered = 60_000L; current = next; reportedPosition = 180_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        assertEquals(60_000L, owner.startPosition(next, 0L, true))
        assertEquals(60_000L, owner.resumed.value?.positionMs)
        port.remembered = 0L
        assertEquals(0L, owner.startPosition(next, 0L, true))
        assertNull(owner.resumed.value)
    }

    @Test
    fun `going back to the start on purpose forgets the old place`() {
        val episode = podcastSong(1L, 300_000L)
        val port = RecordingPort().apply { current = episode }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.persistLongFormProgress(episode, 0L, 300_000L)
        assertEquals("the first seconds alone say nothing", emptyList<Pair<Long, Long>>(), port.persisted)
        owner.persistSeekPosition(episode, 0L, 300_000L, byListener = false)
        assertEquals("following a room is not a choice", emptyList<Pair<Long, Long>>(), port.persisted)
        owner.persistSeekPosition(episode, 0L, 300_000L, byListener = true)
        owner.persistSeekPosition(episode, 60_000L, 300_000L, byListener = true)
        owner.persistSeekPosition(episode, 70_000L, 300_000L, byListener = false)
        owner.persistSeekPosition(podcastSong(3L, 0L), 0L, 0L, byListener = true)
        owner.persistSeekPosition(song(2L, 300_000L), 0L, 300_000L, byListener = true)
        owner.persistSeekPosition(null, 0L, 0L, byListener = true)
        port.rememberEnabled = false
        owner.persistSeekPosition(episode, 0L, 300_000L, byListener = true)
        assertEquals("also when the length is not known yet", listOf(1L to 0L, 1L to 60_000L, 1L to 70_000L, 3L to 0L), port.persisted)
    }

    @Test
    fun `a finished episode starts over even when the last tick was before its end`() {
        val episode = podcastSong(1L, 60_000L)
        val port = RecordingPort().apply { current = episode }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.persistLongFormProgress(episode, 45_000L, 60_000L)
        owner.persistFinished(episode)
        owner.persistFinished(song(2L, 60_000L))
        owner.persistFinished(null)
        owner.setDuration(50_000L)
        owner.persistFinished(episode)
        owner.persistFinished(podcastSong(3L, 0L))
        assertEquals("the length may come from the list or only from the player", listOf(1L to 45_000L, 1L to 0L, 1L to 0L, 3L to 0L), port.persisted)
    }

    @Test
    fun `finishing forgets the place of an episode of unknown length too, but only where places are kept`() {
        val port = RecordingPort()
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }
        owner.persistFinished(podcastSong(1L, 0L))
        owner.persistFinished(song(2L, 1_800_000L))
        owner.persistFinished(song(3L, 0L))
        port.rememberEnabled = false
        owner.persistFinished(podcastSong(4L, 0L))
        assertEquals("no length, long song, song of unknown length, turned off", listOf(1L to 0L, 2L to 0L), port.persisted)
    }

    private fun song(id: Long, durationMs: Long) = SongItem(
        id = id,
        name = "song $id",
        artist = "artist",
        album = "album",
        albumId = 1L,
        durationMs = durationMs,
        coverUrl = null
    )

    private fun podcastSong(id: Long, durationMs: Long) = SongItem(
        id = id,
        name = "episode $id",
        artist = "Show",
        album = SongSourceTags.NETEASE + "Show",
        albumId = 0L,
        durationMs = durationMs,
        coverUrl = null,
        channelId = ListenTogetherChannels.NETEASE
    )

    @Test
    fun `a song continues where it is, or where it was about to start`() {
        val port = RecordingPort().apply { reportedPosition = 30_000L; pendingLoadPosition = 12_000L }
        val owner = PlaybackProgressOwner(port, { first, second -> first.id == second?.id }) { 0L }

        port.playerPosition = 45_000L
        assertEquals(45_000L, owner.resumePositionMs())
        port.playerHasSong = false
        assertEquals("nothing is loaded yet", 30_000L, owner.resumePositionMs())
        port.playerHasSong = true
        port.pendingLoad = true
        assertEquals("the player still has the previous song", 12_000L, owner.resumePositionMs())
    }

    private class RecordingPort : PlaybackProgressPort {
        var playerPosition: Long? = null
        var playerHasSong = true
        var casting = false
        var current: SongItem? = null
        var reportedPosition = 0L
        var playerDuration: Long? = null
        var remembered = 0L
        var rememberEnabled = true
        var queuedChanged = true
        var pendingLoad = false
        var pendingLoadPosition = 0L
        var queueUpdates = 0
        var immediatePersists = 0
        val persisted = mutableListOf<Pair<Long, Long>>()
        val checkpoints = mutableListOf<Pair<Long, Long>>()
        override fun rememberLongFormEnabled(): Boolean = rememberEnabled
        override fun rememberedPosition(song: SongItem): Long = remembered
        override fun writeRememberedPosition(song: SongItem, positionMs: Long) {
            persisted += song.id to positionMs
        }
        override fun checkpointRememberedPosition(song: SongItem, positionMs: Long) {
            checkpoints += song.id to positionMs
        }
        override fun currentSong(): SongItem? = current
        override fun reportedPositionMs(): Long = reportedPosition
        override fun playerPositionMs(): Long? =
            (playerPosition ?: reportedPosition).takeIf { playerHasSong }
        override fun playsOnRenderer(): Boolean = casting
        override fun playerDurationMs(): Long? = playerDuration
        override fun updateQueuedDurationIfUnknown(song: SongItem, durationMs: Long): Boolean {
            queueUpdates++
            return queuedChanged
        }
        override fun replaceCurrentSong(song: SongItem) { current = song }
        override fun scheduleImmediateStatePersist() { immediatePersists++ }
        override fun pendingMediaLoadActive(): Boolean = pendingLoad
        override fun pendingMediaLoadPositionMs(): Long = pendingLoadPosition
    }
}
