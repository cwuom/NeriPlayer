package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.lyrics.resolveEffectiveLocalLyricContent
import moe.ouom.neriplayer.data.local.media.lyrics.resolveEffectiveLocalLyricPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMediaEffectiveLyricContentTest {
    @Test
    fun `sidecar lyrics win over embedded lyrics even when empty`() {
        assertEquals("[00:01]sidecar", resolveEffectiveLocalLyricContent("[00:01]sidecar", "[00:01]embedded"))
        assertEquals("", resolveEffectiveLocalLyricContent("", "[00:01]embedded"))
    }

    @Test
    fun `embedded lyrics are used only when they contain text`() {
        assertEquals("[00:01]embedded", resolveEffectiveLocalLyricContent(null, "[00:01]embedded"))
        assertNull(resolveEffectiveLocalLyricContent(null, " \n "))
        assertNull(resolveEffectiveLocalLyricContent(null, null))
    }

    @Test
    fun `lyric paths are reported only when content was resolved`() {
        assertEquals("/music/song.lrc", resolveEffectiveLocalLyricPath("/music/song.lrc", ""))
        assertNull(resolveEffectiveLocalLyricPath("/music/song.lrc", null))
        assertNull(resolveEffectiveLocalLyricPath(null, "[00:01]sidecar"))
    }
}
