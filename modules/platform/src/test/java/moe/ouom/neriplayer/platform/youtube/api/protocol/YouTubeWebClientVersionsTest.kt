package moe.ouom.neriplayer.platform.youtube.api.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeWebClientVersionsTest {
    @Test
    fun `WEB page versions are replaced and YouTube Music versions are kept`() {
        assertEquals(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_VERSION, resolveWebRemixClientVersion("2.20261217.00.00"))
        assertEquals("1.20261213.16.00", resolveWebRemixClientVersion("1.20261213.16.00"))
    }
}
