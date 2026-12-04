package moe.ouom.neriplayer.core.player.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PauseStackHintTest {
    @Test
    fun `host adapter frames do not push the caller out of the pause log`() {
        val frames = arrayOf(
            frame("PlaybackTransport.kt", 501),
            frame("PlaybackTransport.kt", 320),
            frame("PlayerManager.kt", 900),
            frame("PlayerManagerPlaybackServiceHostPort.kt", 40),
            frame("AudioPlayerService.kt", 804),
            frame("AudioPlayerService.kt", 700),
            frame("AudioPlayerService.kt", 600),
            frame("Handler.java", 10)
        )

        assertEquals(
            "PlaybackTransport.kt:501 <- PlaybackTransport.kt:320 <- PlayerManager.kt:900 <- " +
                "AudioPlayerService.kt:804 <- AudioPlayerService.kt:700 <- AudioPlayerService.kt:600",
            pauseStackHint(frames)
        )
    }

    @Test
    fun `frames without a file name are kept`() {
        val frames = arrayOf(frame(null, -1), frame("PlaybackTransport.kt", 1))

        assertEquals("null:-1 <- PlaybackTransport.kt:1", pauseStackHint(frames))
    }

    private fun frame(fileName: String?, line: Int) =
        StackTraceElement("moe.ouom.Sample", "call", fileName, line)
}
