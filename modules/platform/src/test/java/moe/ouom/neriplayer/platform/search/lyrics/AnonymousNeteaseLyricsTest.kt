package moe.ouom.neriplayer.platform.search.lyrics

import org.junit.Test

class AnonymousNeteaseLyricsTest {
    @Test
    fun `the anonymous client is only created for a search`() {
        anonymousNeteaseLyrics { error("must not be created before it is needed") }
    }
}
