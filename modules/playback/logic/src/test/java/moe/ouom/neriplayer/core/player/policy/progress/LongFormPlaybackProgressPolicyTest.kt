package moe.ouom.neriplayer.core.player.policy.progress

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.netease.podcast.NETEASE_PODCAST_ALBUM_ID
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LongFormPlaybackProgressPolicyTest {
    @Test
    fun `disabled resume ignores saved progress and short songs never persist it`() {
        assertEquals(0L, resolveLongFormPlaybackResumePosition(false, LONG_FORM_PLAYBACK_MIN_DURATION_MS, 0L, 75_000L))
        assertNull(resolveLongFormPlaybackPositionForPersistence(true, LONG_FORM_PLAYBACK_MIN_DURATION_MS - 1L, 75_000L))
        assertEquals(75_000L, resolveLongFormPlaybackPositionForPersistence(true, LONG_FORM_PLAYBACK_MIN_DURATION_MS, 75_000L))
    }
    @Test
    fun `minimum duration content resumes from a remembered position`() {
        val resumePositionMs = resolveLongFormPlaybackResumePosition(
            enabled = true,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            requestedPositionMs = 0L,
            rememberedPositionMs = 75_000L
        )

        assertEquals(75_000L, resumePositionMs)
    }

    @Test
    fun `short content does not use remembered position`() {
        val resumePositionMs = resolveLongFormPlaybackResumePosition(
            enabled = true,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS - 1L,
            requestedPositionMs = 0L,
            rememberedPositionMs = 75_000L
        )

        assertEquals(0L, resumePositionMs)
    }

    @Test
    fun `explicit position takes precedence over remembered position`() {
        val resumePositionMs = resolveLongFormPlaybackResumePosition(
            enabled = false,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            requestedPositionMs = 42_000L,
            rememberedPositionMs = 75_000L
        )

        assertEquals(42_000L, resumePositionMs)
    }

    @Test
    fun `automatic replay does not restore remembered position`() {
        val resumePositionMs = resolveLongFormPlaybackResumePosition(
            enabled = true,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            requestedPositionMs = 0L,
            rememberedPositionMs = 75_000L,
            allowRememberedPosition = false
        )

        assertEquals(0L, resumePositionMs)
    }

    @Test
    fun `positions below five seconds are not resumed or persisted`() {
        val resumePositionMs = resolveLongFormPlaybackResumePosition(
            enabled = true,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            requestedPositionMs = 0L,
            rememberedPositionMs = 4_999L
        )
        val persistedPositionMs = resolveLongFormPlaybackPositionForPersistence(
            enabled = true,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            positionMs = 4_999L
        )

        assertEquals(0L, resumePositionMs)
        assertNull(persistedPositionMs)
    }

    @Test
    fun `positions within thirty seconds of the end are cleared`() {
        val durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS
        val endingPositionMs = durationMs - 30_000L

        assertEquals(
            0L,
            resolveLongFormPlaybackResumePosition(
                enabled = true,
                durationMs = durationMs,
                requestedPositionMs = 0L,
                rememberedPositionMs = endingPositionMs
            )
        )
        assertEquals(
            0L,
            resolveLongFormPlaybackPositionForPersistence(
                enabled = true,
                durationMs = durationMs,
                positionMs = endingPositionMs
            )
        )
    }

    @Test
    fun `disabled setting does not persist long form progress`() {
        val persistedPositionMs = resolveLongFormPlaybackPositionForPersistence(
            enabled = false,
            durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
            positionMs = 75_000L
        )

        assertNull(persistedPositionMs)
    }

    @Test
    fun `five seconds are the first position worth keeping`() {
        assertEquals(5_000L, resolveLongFormPlaybackResumePosition(true, LONG_FORM_PLAYBACK_MIN_DURATION_MS, 0L, 5_000L))
        assertEquals(5_000L, resolveLongFormPlaybackPositionForPersistence(true, LONG_FORM_PLAYBACK_MIN_DURATION_MS, 5_000L))
    }

    @Test
    fun `podcast episodes ignore the minimum duration music needs`() {
        val episode = podcastEpisode(1L, 300_000L)
        val music = episode.copy(artist = "Artist", album = "Album", albumId = 1L)
        assertTrue(episode.isPodcastEpisode())
        assertFalse(music.isPodcastEpisode())
        assertEquals(0L, episode.resumeMinDurationMs())
        assertEquals(LONG_FORM_PLAYBACK_MIN_DURATION_MS, music.resumeMinDurationMs())

        assertEquals(
            120_000L,
            resolveLongFormPlaybackPositionForPersistence(
                enabled = true,
                durationMs = episode.durationMs,
                positionMs = 120_000L,
                minDurationMs = episode.resumeMinDurationMs()
            )
        )
        assertEquals(
            120_000L,
            resolveLongFormPlaybackResumePosition(
                enabled = true,
                durationMs = episode.durationMs,
                requestedPositionMs = 0L,
                rememberedPositionMs = 120_000L,
                minDurationMs = episode.resumeMinDurationMs()
            )
        )
        assertNull(
            resolveLongFormPlaybackPositionForPersistence(
                enabled = true,
                durationMs = music.durationMs,
                positionMs = 120_000L,
                minDurationMs = music.resumeMinDurationMs()
            )
        )
    }

    @Test
    fun `a short episode without a radio name still follows podcast progress rules`() {
        val episode = SongItem(
            id = 2L,
            name = "Short",
            artist = "",
            album = SongSourceTags.NETEASE,
            albumId = NETEASE_PODCAST_ALBUM_ID,
            durationMs = 60_000L,
            coverUrl = null,
            channelId = ListenTogetherChannels.NETEASE
        )
        assertTrue(episode.isPodcastEpisode())
        assertEquals(0L, episode.resumeMinDurationMs())
        assertEquals(1L, episode.resumeMinPositionMs())
        assertEquals(
            20_000L,
            resolveLongFormPlaybackPositionForPersistence(
                enabled = true,
                durationMs = episode.durationMs,
                positionMs = 20_000L,
                minDurationMs = episode.resumeMinDurationMs(),
                minResumePositionMs = episode.resumeMinPositionMs(),
                completionToleranceMs = episode.resumeCompletionToleranceMs()
            )
        )
    }

    @Test
    fun `podcast setting allows short episodes and positions below five seconds`() {
        val episode = podcastEpisode(1L, 20_000L)
        assertEquals(
            2_000L,
            resolveLongFormPlaybackResumePosition(
                enabled = true,
                durationMs = episode.durationMs,
                requestedPositionMs = 0L,
                rememberedPositionMs = 2_000L,
                minDurationMs = episode.resumeMinDurationMs(),
                minResumePositionMs = episode.resumeMinPositionMs(),
                completionToleranceMs = episode.resumeCompletionToleranceMs()
            )
        )
        assertEquals(
            2_000L,
            resolveLongFormPlaybackPositionForPersistence(
                enabled = true,
                durationMs = episode.durationMs,
                positionMs = 2_000L,
                minDurationMs = episode.resumeMinDurationMs(),
                minResumePositionMs = episode.resumeMinPositionMs(),
                completionToleranceMs = episode.resumeCompletionToleranceMs()
            )
        )
    }

    private fun podcastEpisode(id: Long, durationMs: Long) = SongItem(
        id = id,
        name = "Episode",
        artist = "Show",
        album = SongSourceTags.NETEASE + "Show",
        albumId = 0L,
        durationMs = durationMs,
        coverUrl = null,
        channelId = ListenTogetherChannels.NETEASE
    )
}
