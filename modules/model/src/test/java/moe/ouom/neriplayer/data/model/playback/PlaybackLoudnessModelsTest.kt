package moe.ouom.neriplayer.data.model.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackLoudnessModelsTest {
    @Test
    fun `max boost keeps only offered choices and falls back to the previous fixed limit`() {
        PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS.forEach { db ->
            assertEquals(db, normalizePlaybackLoudnessMaxBoostDb(db))
        }
        assertEquals(6, normalizePlaybackLoudnessMaxBoostDb(7))
        assertEquals(6, normalizePlaybackLoudnessMaxBoostDb(-3))
    }

    @Test
    fun `source offsets are clamped to the supported range`() {
        assertEquals(-6, normalizePlaybackLoudnessSourceOffsetDb(-20))
        assertEquals(6, normalizePlaybackLoudnessSourceOffsetDb(20))
        assertEquals(-2, normalizePlaybackLoudnessSourceOffsetDb(-2))
    }

    @Test
    fun `offset follows the actual source and subsonic shares the local offset`() {
        val offsets = PlaybackLoudnessSourceOffsets(
            neteaseDb = -1,
            bilibiliDb = 4,
            youtubeMusicDb = 2,
            localDb = -3
        )

        assertEquals(-1, offsets.offsetDbFor(PlaybackAudioSource.NETEASE))
        assertEquals(4, offsets.offsetDbFor(PlaybackAudioSource.BILIBILI))
        assertEquals(2, offsets.offsetDbFor(PlaybackAudioSource.YOUTUBE_MUSIC))
        assertEquals(-3, offsets.offsetDbFor(PlaybackAudioSource.LOCAL))
        assertEquals(-3, offsets.offsetDbFor(PlaybackAudioSource.SUBSONIC))
        assertEquals(0, offsets.offsetDbFor(null))
        assertEquals(6, PlaybackLoudnessSourceOffsets(bilibiliDb = 40).offsetDbFor(PlaybackAudioSource.BILIBILI))
    }
}
