package moe.ouom.neriplayer.core.player.url.refresh

import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CurrentPlaybackMediaOwnerTest {
    private val owner = CurrentPlaybackMediaOwner()
    private val netease = PlaybackAudioInfo(PlaybackAudioSource.NETEASE)
    private val bili = PlaybackAudioInfo(PlaybackAudioSource.BILIBILI)

    @Test
    fun `starts empty and unresolved`() {
        assertNull(owner.mediaUrl.value)
        assertNull(owner.audioInfo.value)
        assertEquals(0L, owner.resolvedAtMs)
    }

    @Test
    fun `publish methods update only their own value`() {
        owner.publishMediaUrl(URL)
        assertEquals(URL, owner.mediaUrl.value)
        assertNull(owner.audioInfo.value)
        assertEquals(0L, owner.resolvedAtMs)

        owner.publishAudioInfo(netease)
        owner.markResolvedAt(1_234L)

        assertEquals(URL, owner.mediaUrl.value)
        assertEquals(netease, owner.audioInfo.value)
        assertEquals(1_234L, owner.resolvedAtMs)
    }

    @Test
    fun `resolved media url records when it was resolved`() {
        owner.publishResolvedMediaUrl(URL, 9_000L)

        assertEquals(URL, owner.mediaUrl.value)
        assertEquals(9_000L, owner.resolvedAtMs)
    }

    @Test
    fun `an address lasts as long as its source says, otherwise the usual time`() {
        assertTrue("never resolved in this session", owner.isStale(1L, usualMs = 1_000L))
        owner.markResolvedAt(5_000L)
        assertFalse(owner.isStale(5_999L, usualMs = 1_000L))
        assertTrue(owner.isStale(6_000L, usualMs = 1_000L))
        owner.markResolvedAt(5_000L, expiresAtMs = 5_500L)
        assertTrue(owner.isStale(5_500L, usualMs = 1_000L))
        owner.markResolvedAt(5_000L, expiresAtMs = 90_000L)
        assertFalse(owner.isStale(80_000L, usualMs = 1_000L))
        owner.markResolvedAt(5_000L)
        assertTrue("the next song starts over", owner.isStale(80_000L, usualMs = 1_000L))
    }

    @Test
    fun `clearing the url keeps the audio info but forgets the resolve time`() {
        owner.restore(URL, 5_000L, netease)

        owner.clearMediaUrl()

        assertNull(owner.mediaUrl.value)
        assertEquals(0L, owner.resolvedAtMs)
        assertEquals(netease, owner.audioInfo.value)
    }

    @Test
    fun `clear resets all three values and clearResolvedAt only the time`() {
        owner.restore(URL, 5_000L, netease)

        owner.clearResolvedAt()
        assertEquals(URL, owner.mediaUrl.value)
        assertEquals(0L, owner.resolvedAtMs)

        owner.clear()
        assertNull(owner.mediaUrl.value)
        assertNull(owner.audioInfo.value)
        assertEquals(0L, owner.resolvedAtMs)
    }

    @Test
    fun `audio info is replaced only while it is still the expected value`() {
        owner.publishAudioInfo(netease)
        val detailed = netease.copy(sampleRateHz = 96_000)

        assertTrue(owner.replaceAudioInfo(netease, detailed))
        assertEquals(detailed, owner.audioInfo.value)

        assertFalse("stale callback must not overwrite newer info", owner.replaceAudioInfo(netease, bili))
        assertEquals(detailed, owner.audioInfo.value)
    }

    @Test
    fun `restore writes the captured snapshot`() {
        owner.restore(URL, 7_000L, bili)

        assertEquals(URL, owner.mediaUrl.value)
        assertEquals(7_000L, owner.resolvedAtMs)
        assertEquals(bili, owner.audioInfo.value)
    }

    private companion object {
        const val URL = "https://m7.music.126.net/song.flac"
    }
}
