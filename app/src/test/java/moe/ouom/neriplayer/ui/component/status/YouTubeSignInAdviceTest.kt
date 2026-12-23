package moe.ouom.neriplayer.ui.component.status

import java.io.IOException
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNotice
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNoticeException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeSignInAdviceTest {
    private val signedOut = YouTubeAuthBundle()
    private val signedIn = YouTubeAuthBundle(cookies = mapOf("SAPISID" to "a", "SID" to "b"))
    private val membersOnly = YouTubeMusicNoticeException(YouTubeMusicNotice("Premium only", signInCanHelp = true))

    @Test
    fun `signing in is only suggested when it can bring the content back`() {
        assertTrue(youTubeSignInHelps(membersOnly, signedOut))
        assertFalse(youTubeSignInHelps(membersOnly, signedIn))
        assertFalse(youTubeSignInHelps(YouTubeMusicNoticeException(YouTubeMusicNotice("Not available here")), signedOut))
        assertFalse(youTubeSignInHelps(IOException("offline"), signedOut))
    }
}
