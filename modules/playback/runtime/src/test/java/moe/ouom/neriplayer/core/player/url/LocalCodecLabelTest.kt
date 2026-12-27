package moe.ouom.neriplayer.core.player.url

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCodecLabelTest {
    @Test
    fun `raw samples are named after the file`() {
        assertEquals("FLAC", localCodecLabel("audio/raw", "audio/flac", "flac"))
        assertEquals("WAV", localCodecLabel("audio/raw", null, "WAV"))
        assertEquals("AAC", localCodecLabel("audio/mp4a-latm", null, "m4a"))
        assertEquals("FLAC", localCodecLabel("audio/raw", "application/octet-stream", "FLAC"))
        assertNull(localCodecLabel("audio/raw", null, null))
    }
}
