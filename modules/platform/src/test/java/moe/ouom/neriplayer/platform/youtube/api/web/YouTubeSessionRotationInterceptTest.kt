package moe.ouom.neriplayer.platform.youtube.api.web

import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubeSessionRotationInterceptTest {

    @Test
    fun backgroundPagesCannotRotateTheSessionBehindTheSavedAccount() {
        listOf(
            "https://accounts.youtube.com/RotateCookiesPage?origin=https://music.youtube.com&yt_pid=1",
            "https://accounts.youtube.com/RotateCookies",
            "https://accounts.google.com/RotateCookies"
        ).forEach { url ->
            val response = interceptYouTubeSessionRotation(request(url))

            assertEquals(url, 204, response?.statusCode)
            assertEquals(url, -1, response?.data?.read())
        }
    }

    @Test
    fun everyOtherRequestStillReachesTheNetwork() {
        listOf(
            "https://music.youtube.com/",
            "https://www.youtube.com/?themeRefresh=1",
            "https://accounts.youtube.com/accounts/SetSID",
            "https://music.youtube.com/RotateCookies"
        ).forEach { url ->
            assertNull(url, interceptYouTubeSessionRotation(request(url)))
        }
        assertNull(interceptYouTubeSessionRotation(null))
    }

    private fun request(url: String): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = false
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }
}
