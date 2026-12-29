package moe.ouom.neriplayer.core.player.runtime.progress

import moe.ouom.neriplayer.core.player.policy.progress.LONG_FORM_PLAYBACK_MIN_DURATION_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolveLongFormPlaybackPositionForPersistence
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongResumePolicyTest {
    private fun episode(minutes: Double) = SongItem(
        id = 1L, name = "Episode", artist = "Night Harbour", album = SongSourceTags.NETEASE + "Night Harbour", albumId = 0L,
        durationMs = (minutes * 60_000).toLong(), coverUrl = null, channelId = ListenTogetherChannels.NETEASE
    )

    private fun toRemember(song: SongItem, positionMs: Long): Long? = resolveLongFormPlaybackPositionForPersistence(
        enabled = true, durationMs = song.durationMs, positionMs = positionMs, minDurationMs = song.longFormMinDurationMs()
    )

    @Test
    fun `an episode of any length continues while a short song starts over`() {
        val short = episode(5.0)
        assertEquals(120_000L, short.resumablePositionMs(120_000L))
        assertEquals(120_000L, toRemember(short, 120_000L))

        val song = short.copy(albumId = 9L, album = SongSourceTags.NETEASE + "Album")
        assertEquals(0L, song.resumablePositionMs(120_000L))
        assertNull(toRemember(song, 120_000L))
        val long = song.copy(durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS)
        assertEquals(120_000L, long.resumablePositionMs(120_000L))
    }

    /** 下载下来的歌没有专辑和歌手的编号，歌手的同名专辑和播客分不开 */
    @Test
    fun `a downloaded copy has to be long, it could be a song from a self titled album`() {
        for (copy in listOf(episode(5.0).copy(mediaUri = "content://downloads/1"), episode(5.0).copy(localFilePath = "/music/1.mp3"))) {
            assertEquals(0L, copy.resumablePositionMs(120_000L))
            assertNull(toRemember(copy, 120_000L))
            assertEquals(120_000L, copy.copy(durationMs = LONG_FORM_PLAYBACK_MIN_DURATION_MS).resumablePositionMs(120_000L))
        }
    }

    @Test
    fun `an episode counts as finished near its end, later in a short one`() {
        val long = episode(40.0)
        assertEquals(long.durationMs - 30_001L, long.resumablePositionMs(long.durationMs - 30_001L))
        assertEquals(0L, long.resumablePositionMs(long.durationMs - 30_000L))
        assertEquals("finished ones are cleared", 0L, toRemember(long, long.durationMs - 30_000L))

        // 一分钟的一期最后 12 秒才算听完，不然刚过一半就不记了
        val minute = episode(1.0)
        assertEquals(47_999L, minute.resumablePositionMs(47_999L))
        assertEquals(47_999L, toRemember(minute, 47_999L))
        assertEquals(0L, minute.resumablePositionMs(48_000L))
        assertEquals(0L, toRemember(minute, 48_000L))
    }

    @Test
    fun `the first seconds are not worth coming back to`() {
        assertEquals(0L, episode(5.0).resumablePositionMs(4_999L))
        assertNull(toRemember(episode(5.0), 4_999L))
        assertEquals(5_000L, episode(5.0).resumablePositionMs(5_000L))
    }

    @Test
    fun `an episode whose length is not known yet goes on and changes nothing`() {
        val unknown = episode(0.0)
        assertNull(toRemember(unknown, 120_000L))
        assertEquals("finished ones were cleared, so this one was left half way", 120_000L, unknown.resumablePositionMs(120_000L))
        assertEquals(0L, unknown.resumablePositionMs(4_999L))
        assertEquals("a song may be a short one", 0L, unknown.copy(albumId = 9L).resumablePositionMs(120_000L))
    }

    @Test
    fun `only another podcast episode goes on where it was left`() {
        val episode = episode(5.0)
        val other = episode.copy(id = 2L)
        val song = episode.copy(id = 9L, albumId = 9L, album = SongSourceTags.NETEASE + "Album")
        fun resumes(from: SongItem?, to: SongItem?, source: PlaybackCommandSource = PlaybackCommandSource.LOCAL, allowed: Boolean = false) =
            resumesNext(allowed, source, from, to)
        assertTrue(resumes(song, episode))
        assertTrue(resumes(other, episode))
        assertTrue(resumes(null, episode))
        assertFalse("the queue wrapped around to itself", resumes(episode, episode))
        val video = episode.copy(album = SongSourceTags.BILIBILI + "Video", channelId = ListenTogetherChannels.BILIBILI)
        assertTrue("numbers mean nothing across platforms", resumes(video, episode))
        assertTrue("nor for a file on the phone", resumes(episode.copy(album = "Album", artist = "Someone", channelId = null), episode))
        assertFalse(resumes(episode, song))
        val downloaded = episode.copy(id = 3L, durationMs = 60 * 60_000L)
        assertFalse("a long song from a self titled album looks the same", resumes(other, downloaded.copy(mediaUri = "content://downloads/3")))
        assertFalse(resumes(other, downloaded.copy(localFilePath = "/music/3.mp3")))
        assertFalse(resumes(episode, null))
        assertFalse("the room says where to start", resumes(other, episode, PlaybackCommandSource.REMOTE_SYNC))
        assertTrue("asked for by the caller", resumes(episode, song, allowed = true))
    }
}
